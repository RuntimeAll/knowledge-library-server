package com.ruoyi.knowledge.pipeline;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import java.util.Base64;
import java.util.Objects;

/** Reads only hash-bound inline images from this task's frozen input; never filesystem or URL input. */
public final class PipelineInputEvidence {
    private PipelineInputEvidence() { }
    public record Image(byte[] bytes, String mediaType) { }
    public static Image read(PipelineModels.Submission submission, String artifactId) {
        var input = JSON.parseObject(submission.inputJson());
        if (!Objects.equals(KbPipelineStore.hash(submission.inputJson()), submission.inputSha256()))
            { throw new ServiceException("冻结输入已损坏", 503); }
        var attachments = input.getJSONArray("attachments");
        if (attachments == null) { throw new ServiceException("任务未携带此页图，请使用已登记来源原件", 404); }
        for (int index = 0; index < attachments.size(); index++) {
            var item = attachments.getJSONObject(index);
            if (!Objects.equals(artifactId, item.getString("artifactId"))) { continue; }
            byte[] bytes;
            try { bytes = Base64.getDecoder().decode(item.getString("dataBase64")); }
            catch (IllegalArgumentException | NullPointerException error) { throw new ServiceException("页图编码无效", 409); }
            String media = item.getString("mediaType");
            boolean valid = bytes.length > 12 && bytes.length <= 2 * 1024 * 1024 && (
                    "image/png".equals(media) && bytes[0] == (byte) 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G'
                    || "image/jpeg".equals(media) && bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xd8
                    || "image/webp".equals(media) && bytes[0] == 'R' && bytes[1] == 'I' && bytes[8] == 'W' && bytes[9] == 'E');
            if (!valid || !Objects.equals(item.getString("sha256"), com.ruoyi.knowledge.review.KbReviewLedger.hash(bytes)))
                { throw new ServiceException("页图内容、类型或哈希不匹配", 409); }
            return new Image(bytes, media);
        }
        throw new ServiceException("任务页图不存在", 404);
    }
}
