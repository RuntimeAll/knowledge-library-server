package com.ruoyi.web.controller.knowledge;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.publication.PublicationException;
import com.ruoyi.knowledge.publication.XhsFeedbackService;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge/publications/{id}/xhs-feedback")
public class XhsFeedbackController {
    private static final int MAX_BYTES = 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final XhsFeedbackService service;

    public XhsFeedbackController(XhsFeedbackService service) {
        this.service = service;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("@ss.hasPermi('knowledge:publication:edit')")
    @CoreApi(value = "publication.xhsFeedbackWrite", response = Map.class, published = false, streamedJsonRequest = true)
    public AjaxResult write(@PathVariable Long id, HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        JsonNode command;
        try {
            byte[] bytes = request.getInputStream().readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                throw new PublicationException(413, "PAYLOAD_TOO_LARGE", "单次回流数据不能超过 1 MiB");
            }
            command = JSON.readTree(bytes);
        } catch (IOException ignored) {
            // Do not echo parser diagnostics or raw observations.
            throw invalidRequest();
        }
        if (command == null || !command.isObject()) {
            throw invalidRequest();
        }
        return AjaxResult.success(service.write(id, command));
    }

    @GetMapping("/{batchKey}")
    @PreAuthorize("@ss.hasPermi('knowledge:publication:query')")
    @CoreApi(value = "publication.xhsFeedbackRead", response = Map.class, published = false)
    public AjaxResult read(@PathVariable Long id, @PathVariable String batchKey, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return AjaxResult.success(service.read(id, batchKey));
    }

    private static PublicationException invalidRequest() {
        return new PublicationException(400, "INVALID_REQUEST", "请提交单个有效的回流 JSON 对象，字段不得重复");
    }
}
