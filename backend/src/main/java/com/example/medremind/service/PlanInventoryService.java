package com.example.medremind.service;

import com.example.medremind.exception.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.*;

import static java.math.BigDecimal.ZERO;

/** 一条 medication_plans 记录对应一种药。药盒、扣减流水均按原计划隔离。 */
@Service
public class PlanInventoryService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final CryptoService crypto;

    public PlanInventoryService(JdbcTemplate jdbc, ObjectMapper json, CryptoService crypto) {
        this.jdbc = jdbc;
        this.json = json;
        this.crypto = crypto;
    }

    public record Box(String id, BigDecimal quantity, String unit, LocalDate expiryDate, boolean loose,
                      BigDecimal packageSize, boolean shortTerm) {}
    public record Edit(Long revision, List<Box> boxes, BigDecimal threshold, String unit, boolean draft) {}
    public record Plan(String id, String profile, String medicine, String name, long revision,
                       BigDecimal remaining, String stockUnit, LocalDate expiry, BigDecimal size,
                       BigDecimal dose, String doseUnit, BigDecimal threshold, String thresholdUnit,
                       boolean active, boolean paused) {}
    public record Issue(String kind, String title, String body, LocalDate firstShortDate,
                        BigDecimal amount, String unit) {}

    public Plan lock(String planId) { return readPlan(planId,true); }

    public Forecast reportForecast(String planId, LocalDate today) {
        Plan plan = readPlan(planId,false);
        if (plan==null) return null;
        var rows = readBoxes(plan,false);
        if (rows.isEmpty() && plan.remaining!=null)
            rows=List.of(new Box(plan.id,plan.remaining,plan.stockUnit,plan.expiry,false,plan.size,false));
        return predict(plan,rows,today);
    }

    private Plan readPlan(String planId, boolean lock) {
        return jdbc.query("""
            SELECT p.*,m.display_name AS drug_name FROM medication_plans p
            JOIN medicines m ON m.id=p.medicine_id JOIN medication_profiles pr ON pr.id=p.profile_id
            WHERE p.id=? AND p.care_pending=0 AND pr.status='ACTIVE'
            """ + (lock ? " FOR UPDATE" : ""), (rs, n) -> new Plan(planId,rs.getString("profile_id"),rs.getString("medicine_id"),
                rs.getString("drug_name"),rs.getLong("stock_revision"),rs.getBigDecimal("remaining_quantity"),
                rs.getString("quantity_unit"),rs.getObject("expiry_date",LocalDate.class),rs.getBigDecimal("package_size"),
                rs.getBigDecimal("dose_amount"),rs.getString("dose_unit"),rs.getBigDecimal("stock_threshold"),
                rs.getString("threshold_unit"),rs.getObject("deleted_at")==null && "ACTIVE".equals(rs.getString("status")),
                rs.getObject("paused_at")!=null || !rs.getBoolean("reminder_enabled")),planId)
            .stream().findFirst().orElse(null);
    }

    public List<Box> boxes(Plan p) { return readBoxes(p,true); }

    private List<Box> readBoxes(Plan p,boolean lock) {
        return jdbc.query("""
            SELECT id,quantity,unit,expiry_date,loose,package_size FROM plan_stock_boxes
            WHERE plan_id=? AND medicine_id=? ORDER BY expiry_date,id
            """ + (lock ? " FOR UPDATE" : ""), (rs,n) -> new Box(rs.getString(1),rs.getBigDecimal(2),rs.getString(3),
            rs.getObject(4,LocalDate.class),rs.getBoolean(5),rs.getBigDecimal(6),rs.getBoolean(5)),p.id,p.medicine);
    }

    public List<Box> existing(Plan p) {
        List<Box> rows = boxes(p);
        if (!rows.isEmpty() || p.remaining == null && p.expiry == null) return rows;
        // 旧账只有汇总值，首次核对前不凭空生成若干盒，也不补造有效期。
        return List.of(new Box(p.id,p.remaining,p.stockUnit,p.expiry,false,p.size,false));
    }

    public Map<String,Object> view(Plan p, String user) {
        var result = new LinkedHashMap<String,Object>();
        List<Box> rows = existing(p);
        result.put("legacy", !rows.isEmpty() && rows.get(0).id.equals(p.id));
        result.put("revision",p.revision);
        result.put("planId",p.id);
        result.put("medicineId",p.medicine);
        result.put("profileId",p.profile);
        result.put("boxes",rows);
        result.put("threshold",p.threshold==null ? BigDecimal.valueOf(5) : p.threshold);
        result.put("unit",p.thresholdUnit==null ? p.stockUnit : p.thresholdUnit);
        result.put("doseAmount",p.dose);
        result.put("doseUnit",p.doseUnit);
        result.put("issues",issues(p.id));
        var drafts = jdbc.queryForList("SELECT payload FROM plan_stock_drafts WHERE plan_id=? AND user_id=? AND revision=?",
            String.class,p.id,user,p.revision);
        if (!drafts.isEmpty()) {
            try { result.put("draft", json.readValue(crypto.decrypt(drafts.get(0)),Edit.class)); }
            catch (Exception e) { throw invalid("草稿读取失败，请重试"); }
        }
        return result;
    }

    public List<Issue> issues(String planId) {
        return jdbc.query("SELECT * FROM plan_stock_issues WHERE plan_id=? ORDER BY kind",
            (rs,n) -> new Issue(rs.getString("kind"),rs.getString("title"),rs.getString("body"),
                rs.getObject("first_short_date",LocalDate.class),rs.getBigDecimal("amount"),rs.getString("unit")),planId);
    }

    public void save(Plan p, Edit edit, String user) {
        if (edit.revision==null || edit.revision != p.revision) throw new BusinessException("STALE_INVENTORY",
            "库存已变化，请重新打开编辑并核对余量",HttpStatus.CONFLICT);
        if (edit.boxes == null || edit.boxes.size()>2000) throw invalid("请检查药盒数量");
        List<Box> old = existing(p);
        Set<String> missing = new HashSet<>();
        for (Box box : old) missing.add(box.id);
        for (Box b : edit.boxes) {
            if (b==null || b.id!=null && !missing.remove(b.id)) throw invalid("药盒记录不属于本计划或重复提交");
        }
        if (!missing.isEmpty()) throw invalid("不能移除旧盒，请填写实际剩余量");
        jdbc.update("DELETE FROM plan_stock_drafts WHERE plan_id=? AND user_id=?",p.id,user);
        if (edit.draft) {
            String payload;
            try { payload = crypto.encrypt(json.writeValueAsString(edit)); }
            catch(Exception e) { throw invalid("草稿保存失败，请重试"); }
            jdbc.update("INSERT INTO plan_stock_drafts(plan_id,user_id,revision,payload) VALUES(?,?,?,?)",
                p.id,user,p.revision,payload);
            return;
        }
        if (edit.boxes.isEmpty()) throw invalid("请至少填写一盒库存");
        if (!amount(edit.threshold) || !validUnit(edit.unit)) throw invalid("请填写低库存阈值及单位");
        boolean match = false;
        Map<String,BigDecimal> totals = new HashMap<>();
        int index = 0;
        for (Box b : edit.boxes) {
            String prefix = "第" + (++index) + "盒：";
            if (!amount(b.quantity) || !validUnit(b.unit) || b.expiryDate==null || b.expiryDate.getYear()<1000
                || b.expiryDate.getYear()>9999) throw invalid(prefix+"请填写实际余量、单位和有效期");
            if (b.loose && (!amount(b.packageSize) || !b.shortTerm ||
                b.quantity.multiply(BigDecimal.valueOf(2)).compareTo(b.packageSize)>=0))
                throw invalid(prefix+"散装小袋需确认短期使用、有效期可核实且余量少于原包装半盒");
            match |= same(b.unit,edit.unit);
            BigDecimal total=totals.merge(unitKey(b.unit),b.quantity,BigDecimal::add);
            if (total.compareTo(BigDecimal.valueOf(99999999.99))>0) throw invalid("登记数量超出范围");
            if (b.id==null || p.id.equals(b.id)) {
                insert(p.id,p.medicine,b);
            } else {
                if (!same(old.stream().filter(row -> row.id.equals(b.id)).findFirst().orElseThrow().unit,b.unit)
                    && jdbc.queryForObject("SELECT COUNT(*) FROM plan_stock_allocations WHERE box_id=?",Integer.class,b.id)>0)
                    throw invalid(prefix+"该盒已有扣减流水，不可直接修改单位");
                if (jdbc.update("""
                    UPDATE plan_stock_boxes SET quantity=?,unit=?,expiry_date=?,loose=?,package_size=?
                     WHERE id=? AND plan_id=? AND medicine_id=?
                    """, b.quantity,b.unit.trim(),Date.valueOf(b.expiryDate),b.loose,b.loose?b.packageSize:null,
                    b.id,p.id,p.medicine)!=1) throw invalid("原药盒已变更");
            }
        }
        if (!match) throw invalid("低库存阈值单位必须与库存单位一致");
        jdbc.update("UPDATE medication_plans SET stock_threshold=?,threshold_unit=? WHERE id=?",
            edit.threshold,edit.unit.trim(),p.id);
        sync(p);
    }

    private void insert(String id, String drug, Box b) {
        jdbc.update("""
            INSERT INTO plan_stock_boxes(id,plan_id,medicine_id,quantity,unit,expiry_date,loose,package_size)
            VALUES (?,?,?,?,?,?,?,?)
            """, UUID.randomUUID().toString(),id,drug,b.quantity,b.unit.trim(),Date.valueOf(b.expiryDate),
            b.loose,b.loose ? b.packageSize : null);
    }

    public void initBoxes(String id, String drug, int count, BigDecimal size, String unit, LocalDate expiry) {
        if (size==null || unit==null || expiry==null) return;
        for(int n=0;n<count;n++) insert(id,drug,new Box(null,size,unit,expiry,false,null,false));
        jdbc.update("UPDATE medication_plans SET stock_threshold=5,threshold_unit=? WHERE id=?",unit,id);
    }

    private static boolean amount(BigDecimal n) {
        return n!=null && n.signum()>=0 && n.scale()<=2 && n.compareTo(BigDecimal.valueOf(99999999.99))<=0;
    }
    private static boolean validUnit(String unit) {
        return unit!=null && !unit.isBlank() && unit.trim().length()<=16 && unit.trim().matches("[a-zA-Z一-龥μµ]+");
    }
    private static String unitKey(String unit) {
        String key = unit.trim().toLowerCase(Locale.ROOT);
        return key.equals("ml") ? "毫升" : key;
    }
    static boolean same(String a, String b) {
        return a!=null && b!=null && !a.isBlank() && unitKey(a).equals(unitKey(b));
    }
    private static BusinessException invalid(String message) {
        return new BusinessException("INVALID_STOCK",message,HttpStatus.BAD_REQUEST);
    }

    // 兼容旧列表。不同单位不得合计，汇总有效期只展示有余量的最早一盒。
    public void sync(Plan p) {
        List<Box> rows=boxes(p);
        if (rows.isEmpty()) return;
        String unit=rows.get(0).unit;
        boolean uniform=rows.stream().allMatch(b -> same(unit,b.unit));
        BigDecimal qty=uniform ? rows.stream().map(Box::quantity).reduce(ZERO,BigDecimal::add) : null;
        LocalDate expiry=rows.stream().filter(b->b.quantity.signum()>0).map(Box::expiryDate).findFirst().orElse(null);
        jdbc.update("""
            UPDATE medication_plans SET remaining_quantity=?,quantity_unit=?,expiry_date=?,stock_revision=stock_revision+1
            WHERE id=?
            """,qty,uniform?unit:null,expiry==null?null:Date.valueOf(expiry),p.id);
    }

    // 实际服用和更正才改库存。先撤回同一记录的原分摊，再按最早有效期重新分摊。
    public BigDecimal allocate(Plan p, String record, BigDecimal previous, BigDecimal quantity,
                               String unit, LocalDate today) {
        var parts=jdbc.queryForList("""
            SELECT a.box_id,a.amount,b.unit FROM plan_stock_allocations a
            JOIN plan_stock_boxes b ON b.id=a.box_id WHERE a.record_id=? AND b.plan_id=? AND b.medicine_id=?
            """,record,p.id,p.medicine);
        if (previous!=null && previous.signum()>0 && parts.isEmpty())
            throw invalid("此记录早于分盒盘点，无法确定原药盒，请先核对库存");
        for (var part:parts) {
            jdbc.update("UPDATE plan_stock_boxes SET quantity=quantity+? WHERE id=? AND plan_id=?",
                part.get("amount"),part.get("box_id"),p.id);
        }
        jdbc.update("DELETE FROM plan_stock_allocations WHERE record_id=?",record);
        BigDecimal used=ZERO;
        if (quantity!=null && quantity.signum()>0) for (Box box:boxes(p)) {
            if (box.expiryDate.isBefore(today) || !same(unit,box.unit) || box.quantity.signum()==0) continue;
            BigDecimal take=quantity.subtract(used).min(box.quantity);
            jdbc.update("UPDATE plan_stock_boxes SET quantity=quantity-? WHERE id=? AND plan_id=?",take,box.id,p.id);
            jdbc.update("INSERT INTO plan_stock_allocations(record_id,box_id,amount) VALUES(?,?,?)",record,box.id,take);
            used=used.add(take);
            if (quantity.compareTo(used)==0) break;
        }
        if (!parts.isEmpty() || used.signum()>0) sync(p);
        return used.signum()>0 ? used : null;
    }

    public record Forecast(boolean known, BigDecimal usable, LocalDate first, BigDecimal gap, boolean expiryLimited, LocalDate exhaustedOn) {
        Forecast(boolean known, BigDecimal usable, LocalDate first, BigDecimal gap, boolean expiryLimited) {
            this(known,usable,first,gap,expiryLimited,null);
        }
    }

    /** 按时点模拟消耗，完全不写入药盒。有效期当天仍有效。 */
    public Forecast predict(Plan p, List<Box> rows, LocalDate today) {
        String thresholdUnit=p.thresholdUnit!=null?p.thresholdUnit:p.stockUnit;
        BigDecimal usable=ZERO, total=ZERO;
        boolean seen=false, known=p.dose!=null && p.dose.signum()>0 && p.doseUnit!=null;
        List<Box> ordered=new ArrayList<>();
        for (Box box:rows) {
            if (box.quantity==null) return new Forecast(false,null,null,null,false);
            if (same(box.unit,thresholdUnit)) {
                seen=true;
                if (box.expiryDate==null || !box.expiryDate.isBefore(today)) usable=usable.add(box.quantity);
            }
            if (!same(box.unit,p.doseUnit)) continue;
            if (box.expiryDate==null && box.quantity.signum()>0) known=false;
            total=total.add(box.quantity);
            if (box.expiryDate!=null && !box.expiryDate.isBefore(today)) ordered.add(box);
        }
        if (!seen) usable=null;
        if (!known || rows.stream().noneMatch(b -> same(b.unit,p.doseUnit)))
            return new Forecast(false,usable,null,null,false);
        if (p.paused || !p.active) return new Forecast(true,usable,null,ZERO,false);
        var times=jdbc.queryForList("""
            SELECT scheduled_at FROM reminder_tasks WHERE plan_id=? AND status='PENDING'
            ORDER BY scheduled_at,id
            """,java.time.LocalDateTime.class,p.id);
        int index=0;
        LocalDate first=null, exhausted=null;
        BigDecimal unallocated=total;
        BigDecimal balance=ZERO, gap=ZERO;
        for (var time:times) {
            LocalDate day=time.toLocalDate().isBefore(today)?today:time.toLocalDate();
            BigDecimal need=p.dose;
            while (need.signum()>0 && index<ordered.size()) {
                Box b=ordered.get(index);
                if (b.expiryDate.isBefore(day)) { index++; balance=ZERO; continue; }
                if (balance.signum()==0) balance=b.quantity;
                BigDecimal take=balance.min(need);
                need=need.subtract(take);
                unallocated=unallocated.subtract(take);
                if (take.signum()>0 && unallocated.signum()==0) exhausted=day;
                balance=balance.subtract(take);
                if (balance.signum()==0) index++;
            }
            if (need.signum()>0) {
                if (first==null) first=day;
                gap=gap.add(need);
            }
        }
        return new Forecast(true,usable,first,gap,total.compareTo(p.dose.multiply(BigDecimal.valueOf(times.size())))>=0,exhausted);
    }
}
