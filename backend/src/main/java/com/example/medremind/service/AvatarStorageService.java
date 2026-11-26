package com.example.medremind.service;

import com.example.medremind.exception.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.UUID;

/**
 * 头像图片的落盘与读取。
 *
 * 为什么不存数据库 BLOB：头像会跟着 /me、登录响应一起被查出来，
 * 塞进去等于每次读账号资料都要多搬几万字节；而静态文件可以让浏览器缓存，
 * 换头像时文件名是新的 UUID，缓存也不必主动失效。
 *
 * 为什么不让前端直接存 data URL：那串 base64 会被写进 users.avatar，
 * 每行几万字符，还得跟着每个会话回传。存路径、文件放磁盘，账号表才保持可读。
 */
@Service
public class AvatarStorageService {
    /** 对外访问前缀。AuthService 用它判断"这个值是不是本站上传的图片" */
    public static final String URL_PREFIX = "/api/v1/avatars/";

    /**
     * 落盘前的上限：超过就直接拒绝，不必先解码。
     * 解码本身也要内存（一张 8000×8000 的图解码后约 256MB），
     * 先按字节挡住了，才谈得上后面缩放到 512。
     */
    private static final long MAX_UPLOAD_BYTES = 8L * 1024 * 1024;

    /** 头像最长边。手机屏幕上的头像不会超过 200px，512 已足够两倍屏使用 */
    private static final int MAX_SIDE = 512;

    /** 只认自己生成的文件名：UUID + 固定后缀，同时挡住 ../ 这类路径穿越 */
    private static final String FILE_NAME_PATTERN = "[0-9a-fA-F-]{36}\\.(png|jpg)";

    private final Path dir;

    public AvatarStorageService(@Value("${app.upload.avatar-dir:uploads/avatars}") String dir) {
        this.dir = Paths.get(dir).toAbsolutePath().normalize();
    }

    /**
     * 保存一张头像，返回可直接放进 users.avatar 的相对路径。
     *
     * 所有图片都会被重新编码：一是把尺寸收敛到 512（几十兆的原图也只占几十 KB），
     * 二是顺手剥掉 EXIF——手机照片里常带拍摄地点，把原图直接对外提供等于把位置也公开了。
     */
    public String store(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException("AVATAR_EMPTY", "请选择要上传的图片", HttpStatus.BAD_REQUEST);
        }
        if (file.getSize() > MAX_UPLOAD_BYTES) {
            throw new BusinessException("AVATAR_TOO_LARGE", "图片不能超过 8MB", HttpStatus.BAD_REQUEST);
        }

        BufferedImage source;
        try (InputStream in = file.getInputStream()) {
            // ImageIO.read 对非图片返回 null（而不是抛异常），所以这一行同时是格式校验
            source = ImageIO.read(in);
        } catch (IOException e) {
            throw new BusinessException("AVATAR_UNREADABLE", "图片读取失败，请换一张试试", HttpStatus.BAD_REQUEST);
        }
        if (source == null || source.getWidth() <= 0 || source.getHeight() <= 0) {
            throw new BusinessException("AVATAR_NOT_IMAGE", "只支持 JPG、PNG、GIF、WEBP 等图片格式", HttpStatus.BAD_REQUEST);
        }

        boolean alpha = source.getColorModel().hasAlpha();
        BufferedImage output = scale(source, alpha);
        String name = UUID.randomUUID() + (alpha ? ".png" : ".jpg");

        try {
            Files.createDirectories(dir);
            Path target = dir.resolve(name).normalize();
            // 防御性检查：name 是自己生成的，理论上不会越界，但写文件前多一行更稳妥
            if (!target.startsWith(dir)) {
                throw new BusinessException("AVATAR_SAVE_FAILED", "头像保存失败，请稍后再试", HttpStatus.INTERNAL_SERVER_ERROR);
            }
            if (!ImageIO.write(output, alpha ? "png" : "jpg", target.toFile())) {
                throw new BusinessException("AVATAR_SAVE_FAILED", "头像保存失败，请稍后再试", HttpStatus.INTERNAL_SERVER_ERROR);
            }
        } catch (IOException e) {
            throw new BusinessException("AVATAR_SAVE_FAILED", "头像保存失败，请稍后再试", HttpStatus.INTERNAL_SERVER_ERROR);
        }

        return URL_PREFIX + name;
    }

    /** 这个值是不是本站上传的图片路径（区别于 a1..a8 预置编号） */
    public boolean isUploaded(String avatar) {
        return avatar != null && avatar.startsWith(URL_PREFIX);
    }

    /**
     * 换头像后删掉旧文件。
     *
     * 不删的话磁盘上会堆满再也不会被引用的图片——用户每换一次就多一张，
     * 而这种垃圾没有任何地方会去回收。删除失败不影响主流程（图片已经换成功了）。
     */
    public void deleteUploaded(String avatar) {
        if (!isUploaded(avatar)) return;
        Path target = resolve(avatar.substring(URL_PREFIX.length()));
        if (target == null) return;
        try {
            Files.deleteIfExists(target);
        } catch (IOException ignored) {
            // 删不掉只是留下一个孤儿文件，不该让"换头像"整体失败
        }
    }

    /**
     * 把请求里的文件名解析成磁盘文件；不合法或不存在都返回 null。
     *
     * 必须走白名单式的文件名格式校验：直接 resolve 用户传来的字符串，
     * 一个 ../../application.yml 就能把配置文件读出去。
     */
    public Path resolve(String fileName) {
        if (fileName == null || !fileName.matches(FILE_NAME_PATTERN)) return null;
        Path target = dir.resolve(fileName).normalize();
        if (!target.startsWith(dir) || !Files.isRegularFile(target)) return null;
        return target;
    }

    private BufferedImage scale(BufferedImage source, boolean alpha) {
        int width = source.getWidth();
        int height = source.getHeight();
        double ratio = Math.min(1d, (double) MAX_SIDE / Math.max(width, height));
        int targetWidth = Math.max(1, (int) Math.round(width * ratio));
        int targetHeight = Math.max(1, (int) Math.round(height * ratio));

        BufferedImage output = new BufferedImage(targetWidth, targetHeight,
            alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = output.createGraphics();
        try {
            // JPEG 没有透明通道，先铺白底；否则透明区域会被画成黑色
            if (!alpha) {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, targetWidth, targetHeight);
            }
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(source, 0, 0, targetWidth, targetHeight, null);
        } finally {
            g.dispose();
        }
        return output;
    }
}
