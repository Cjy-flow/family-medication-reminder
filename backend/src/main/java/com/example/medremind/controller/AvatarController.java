package com.example.medremind.controller;

import com.example.medremind.service.AvatarStorageService;
import com.example.medremind.domain.User;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;

/**
 * 读取已上传的头像图片。
 *
 * 单独开一个只读端点，而不是把 uploads 目录整个挂成静态资源：
 * 挂目录会连带把未来放进该目录的任何文件都暴露出去，而这里只会吐
 * 符合「UUID + png/jpg」命名规则的文件，正则之外的一律 404。
 *
 * 需要登录并校验图片属于当前账号；前端携带令牌取 Blob 后再显示。
 */
@RestController
@RequestMapping("/api/v1/avatars")
public class AvatarController {
    private final AvatarStorageService storage;

    public AvatarController(AvatarStorageService storage) {
        this.storage = storage;
    }

    @GetMapping("/{fileName}")
    public ResponseEntity<Resource> read(@AuthenticationPrincipal User user, @PathVariable String fileName) {
        if (user == null || !(AvatarStorageService.URL_PREFIX + fileName).equals(user.getAvatar())) {
            return ResponseEntity.notFound().build();
        }
        Path file = storage.resolve(fileName);
        if (file == null) return ResponseEntity.notFound().build();

        MediaType type = fileName.endsWith(".png") ? MediaType.IMAGE_PNG : MediaType.IMAGE_JPEG;
        return ResponseEntity.ok()
            .contentType(type)
            // 私人头像不进入共享缓存。
            .cacheControl(CacheControl.noStore())
            // 防止浏览器把图片当别的类型嗅探执行
            .header("X-Content-Type-Options", "nosniff")
            .body(new FileSystemResource(file));
    }
}
