package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.publication.PublicationMaterialLinkService;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Link;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Request;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.RevokeRequest;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge/publications/{id}/material-link")
public class PublicationMaterialLinkController {
    private final PublicationMaterialLinkService links;

    public PublicationMaterialLinkController(PublicationMaterialLinkService links) {
        this.links = links;
    }

    @GetMapping
    @PreAuthorize("@ss.hasPermi('knowledge:publication:query') && @ss.hasPermi('knowledge:publication:sale')")
    @CoreApi(value = "publication.materialLinkGet", published = false, response = Link.class)
    public AjaxResult get(@PathVariable Long id, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return AjaxResult.success(links.get(id));
    }

    @PostMapping
    @PreAuthorize("@ss.hasPermi('knowledge:publication:sale')")
    @CoreApi(value = "publication.materialLinkIssue", published = false, response = Link.class)
    public AjaxResult issue(@PathVariable Long id, @Valid @RequestBody Request command, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return AjaxResult.success(links.issue(id, command));
    }

    @PostMapping("/revoke")
    @PreAuthorize("@ss.hasPermi('knowledge:publication:sale')")
    @CoreApi(value = "publication.materialLinkRevoke", published = false, response = Link.class)
    public AjaxResult revoke(@PathVariable Long id, @Valid @RequestBody RevokeRequest command, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return AjaxResult.success(links.revoke(id, command));
    }
}
