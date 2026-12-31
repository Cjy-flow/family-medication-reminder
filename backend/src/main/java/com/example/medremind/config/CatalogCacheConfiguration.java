package com.example.medremind.config;

import org.springframework.cache.Cache;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.slf4j.LoggerFactory;

@Configuration(proxyBeanMethods = false)
public class CatalogCacheConfiguration implements CachingConfigurer {
    private volatile boolean available = true;

    public boolean available() { return available; }

    // 写失效也可能失败。故障后本实例绕过目录缓存，直到清理旧键并重启。
    private synchronized void bypass(RuntimeException failure, Cache cache) {
        if (!(failure instanceof DataAccessException) || !"medicineCatalog".equals(cache.getName())) {
            throw failure;
        }
        if (available) {
            available = false;
            LoggerFactory.getLogger(getClass()).warn("公共药品缓存不可用，已切换为数据库查询");
        }
    }

    @Override
    public CacheErrorHandler errorHandler() {
        return new CacheErrorHandler() {
            public void handleCacheGetError(RuntimeException e, Cache c, Object k) { bypass(e,c); }
            public void handleCachePutError(RuntimeException e, Cache c, Object k, Object v) { bypass(e,c); }
            public void handleCacheEvictError(RuntimeException e, Cache c, Object k) { bypass(e,c); }
            public void handleCacheClearError(RuntimeException e, Cache c) { bypass(e,c); }
        };
    }
}
