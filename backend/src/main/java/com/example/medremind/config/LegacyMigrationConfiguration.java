package com.example.medremind.config;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;
import javax.sql.DataSource;
import org.flywaydb.core.api.ResourceProvider;
import org.flywaydb.core.api.resource.LoadableResource;
import org.springframework.boot.autoconfigure.flyway.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.*;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/** 新库使用不切库、按需写入演示关联的 SQL。旧库按已安装版本校验原文件，禁止 repair 或关闭校验。 */
@Configuration
public class LegacyMigrationConfiguration {
    @Bean
    FlywayConfigurationCustomizer historicalChecksums(DataSource db) {
        return config -> {
            try (Connection c = db.getConnection()) {
                if (!c.getMetaData().getDatabaseProductName().equals("MySQL")) return;
                var legacy = new HashSet<String>();
                try (var s = c.createStatement()) {
                    if (!s.executeQuery("SHOW TABLES LIKE 'flyway_schema_history'").next()) return;
                    var r = s.executeQuery("SELECT version,checksum FROM flyway_schema_history WHERE success=1 AND version IN ('1','28')");
                    while (r.next()) {
                        if (("1".equals(r.getString(1)) && r.getInt(2)==913004158) ||
                            ("28".equals(r.getString(1)) && r.getInt(2)==-928611602)) legacy.add("V"+r.getString(1)+"__");
                    }
                }
                if (!legacy.isEmpty()) config.resourceProvider(new InstalledScripts(legacy));
            } catch (SQLException | IOException e) { throw new IllegalStateException("无法校验历史迁移",e); }
        };
    }

    private static class InstalledScripts implements ResourceProvider {
        private final Map<String,LoadableResource> scripts = new LinkedHashMap<>();
        InstalledScripts(Set<String> legacy) throws IOException {
            var resolver = new PathMatchingResourcePatternResolver();
            for (Resource file:resolver.getResources("classpath*:db/migration/*")) {
                String name = file.getFilename();
                Resource source = legacy.stream().anyMatch(name::startsWith)
                    ? resolver.getResource("classpath:db/legacy/"+name) : file;
                if (scripts.putIfAbsent(name,new Script(source))!=null) throw new IOException("重复迁移 "+name);
            }
        }
        public LoadableResource getResource(String name) { return scripts.get(name); }
        public Collection<LoadableResource> getResources(String prefix,String[] suffixes) {
            return scripts.values().stream().filter(s -> s.getFilename().startsWith(prefix) &&
                Arrays.stream(suffixes).anyMatch(s.getFilename()::endsWith)).toList();
        }
    }

    private static class Script extends LoadableResource {
        private final Resource file;
        Script(Resource file) { this.file=file; }
        public String getFilename(){return file.getFilename();}
        public String getRelativePath(){return getFilename();}
        public String getAbsolutePath(){return file.getDescription();}
        public String getAbsolutePathOnDisk(){return null;}
        public Reader read(){
            try { return new InputStreamReader(file.getInputStream(),StandardCharsets.UTF_8); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        }
    }
}
