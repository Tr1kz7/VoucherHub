package com.hmdp.controller;

import cn.hutool.core.util.StrUtil;
import com.hmdp.dto.Result;
import com.hmdp.constant.SystemConstants;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.UUID;

/**
 * 探店笔记图片接口。
 *
 * 图片写入后端与 Nginx 共用的目录，由 Nginx 通过 /imgs/ 路径提供访问。
 */
@Slf4j
@RestController
@RequestMapping("upload")
public class UploadController {
    private final Path imageDirectory;

    public UploadController(@Value("${HMDP_UPLOAD_DIR:" + SystemConstants.IMAGE_UPLOAD_DIR + "}") String imageDirectory) {
        this.imageDirectory = Paths.get(imageDirectory).toAbsolutePath().normalize();
    }

    /**
     * 校验图片文件的后缀并保存，返回相对图片目录的路径供前端预览。
     */
    @PostMapping("blog")
    public Result uploadImage(@RequestParam("file") MultipartFile image) {
        try {
            String suffix = StrUtil.subAfter(image.getOriginalFilename(), ".", true);
            if (image.isEmpty() || suffix == null || !suffix.toLowerCase(Locale.ROOT).matches("jpe?g|png|gif|webp")) {
                return Result.fail("请选择 JPG、PNG、GIF 或 WebP 图片");
            }
            String fileName = createNewFileName(suffix.toLowerCase(Locale.ROOT));
            Path destination = imageDirectory.resolve(fileName.substring(1));
            Files.createDirectories(destination.getParent());
            image.transferTo(destination.toFile());
            log.debug("文件上传成功，{}", fileName);
            return Result.ok(fileName);
        } catch (IOException e) {
            throw new RuntimeException("文件上传失败", e);
        }
    }

    /**
     * 删除指定的笔记上传图片。兼容原始相对路径和带 /imgs/ 前缀的访问路径。
     */
    @GetMapping("/blog/delete")
    public Result deleteBlogImg(@RequestParam("name") String filename) throws IOException {
        String relative = filename.replaceFirst("^/?(?:imgs/)?", "");
        // 仅接受上传接口生成的目录和文件名格式。
        if (!relative.matches("blogs/\\d{1,2}/\\d{1,2}/[a-zA-Z0-9-]+\\.(?i:jpe?g|png|gif|webp)")) {
            return Result.fail("错误的文件名称");
        }
        Files.deleteIfExists(imageDirectory.resolve(relative));
        return Result.ok();
    }

    /**
     * 用 UUID 生成文件名，并按哈希值拆分两级子目录，避免图片集中在同一目录。
     */
    private String createNewFileName(String suffix) {
        String name = UUID.randomUUID().toString();
        int hash = name.hashCode();
        int d1 = hash & 0xF;
        int d2 = (hash >> 4) & 0xF;
        return StrUtil.format("/blogs/{}/{}/{}.{}", d1, d2, name, suffix);
    }
}
