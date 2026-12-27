package com.ruoyi.knowledge.courseware;

import static com.ruoyi.knowledge.courseware.Courseware.check;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.KbAssetServiceImpl;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/** No network request to a supplied URL. Only an administrator's uploaded bytes can become public. */
@Component
public class CoursewareStorage {
    static final String ADVENTURE="https://www.jpjia.cn/simple/yuejing-adventure/";
    private static final Pattern DEPENDENCY=Pattern.compile(
        "(?:\\b(?:src|href|poster)\\s*=\\s*['\"]?(?![\"']|data:|#)|\\b(?:fetch|import|url)\\s*\\(|" +
        "\\b(?:XMLHttpRequest|WebSocket|EventSource|Worker)\\b|@import\\b|location\\s*(?:\\.|=)|" +
        "\\bhttps?://(?!www\\.w3\\.org/))", Pattern.CASE_INSENSITIVE);
    private final IKbAssetService assets;
    public CoursewareStorage(IKbAssetService assets) { this.assets=assets; }
    public record Content(InputStream stream,String type,long length,String hash) {}
    record File(String name,byte[] bytes,String mime,String digest,boolean offline) {
        String format() { return mime.equals("application/pdf")?"PDF":"HTML"; }
    }

    static File inspect(MultipartFile part,boolean cover) {
        check(part!=null && !part.isEmpty() && part.getSize()<=10485760,"请选择不超过 10 MB 的文件",400);
        String name=Courseware.label(part.getOriginalFilename(),255);
        String lower=name.toLowerCase(Locale.ROOT);
        byte[] bytes;
        try { bytes=part.getBytes(); }
        catch (IOException e) { throw new ServiceException("读取课件失败",400); }
        String type;
        boolean offline=false;
        if (cover) {
            type=coverType(bytes);
        } else if (lower.endsWith(".pdf")) {
            check(start(bytes,"%PDF-"),"PDF 内容无效",400);
            type="application/pdf"; offline=true;
        } else {
            check(lower.endsWith(".html") || lower.endsWith(".htm"),"仅支持 HTML、PDF 格式",400);
            String html;
            try { html=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(); }
            catch(CharacterCodingException ex) { throw new ServiceException("HTML 课件必须使用 UTF-8 编码",400); }
            check(!html.contains("\u0000") && html.contains("<") && html.contains(">"),"HTML 文件内容无效",400);
            type="text/html";
            offline=!DEPENDENCY.matcher(html).find();
        }
        return new File(name,bytes,type,KbAssetServiceImpl.sha256(bytes),offline);
    }
    private static boolean start(byte[] bytes,String magic) {
        return bytes.length>=magic.length() && new String(bytes,0,magic.length(), StandardCharsets.ISO_8859_1).equals(magic);
    }
    private static String coverType(byte[] b) {
        if (start(b,"\u0089PNG\r\n\u001a\n")) { return "image/png"; }
        if (start(b,"\u00ff\u00d8\u00ff")) { return "image/jpeg"; }
        if (b.length>=12 && start(b,"RIFF") && "WEBP".equals(new String(b,8,4,StandardCharsets.US_ASCII))) {
            return "image/webp";
        }
        throw new ServiceException("封面须为 PNG、JPEG 或 WebP 图片",400);
    }
    KbAsset store(File file) {
        String key=(file.offline()?"cw:local:":"cw:stream:")+file.digest()+":"+
            KbAssetServiceImpl.sha256(file.name().getBytes(StandardCharsets.UTF_8)).substring(0,24);
        var a=assets.uploadBytes(file.bytes(),file.name(),file.mime(),"PRODUCT_ORIGINAL",null,key);
        check(a.getSha256().equals(file.digest()) && file.mime().equals(a.getContentType()),"文件摘要或类型不一致",409);
        return a;
    }
    void confirm(long id,File file) {
        var a=assets.requireOriginal(id);
        check("PRODUCT_ORIGINAL".equals(a.getPurpose()) && file.digest().equals(a.getSha256())
            && file.mime().equals(a.getContentType()),"课件文件已变化",409);
    }
    Content open(CoursewareRepository.Entry e,boolean cover) {
        check(!cover || e.coverAssetId()!=null,"暂无封面",404);
        long id=cover?Long.parseLong(e.coverAssetId()):e.assetId();
        var a=assets.getAsset(id);
        String mime=a.getContentType();
        check("READY".equals(a.getStatus()) && "PRODUCT_ORIGINAL".equals(a.getPurpose())
            && (cover ? java.util.Set.of("image/jpeg","image/png","image/webp").contains(mime)
            : java.util.Set.of("application/pdf","text/html").contains(mime)),"课件文件不可用",404);
        return new Content(assets.openContent(id),mime,a.getFileSize(),a.getSha256());
    }
}
