# 备课帮课件

仅管理员 1 可以上传、改公开状态、整理目录和更新文件。管理员账号凭证不得附加到公开地址。公开访问仅返回已公开的当前课件；缺失和撤下统一返回 404。发布前执行 sql/knowledge-courseware-20261227.sql。APP 与教师站按 workId 同步，旧文件夹和本机存储不决定公开状态。

- GET /public/courseware/list 与 GET /knowledge/courseware/list 都可用 folderId、q、format、sort、pageNum、pageSize，目录过滤含下级；默认 24 条，最多 100 条。排序支持 newest、oldest、name、nameDesc。管理列表另可指定 isPublic。
- GET /public/courseware/{workId} 获取当前元数据。/file 与 /cover 子路径分发原始内容，禁止嗅探，禁止长期缓存。HTML 使用隔离沙箱，展示页面不得将 HTML 直接放入管理站 DOM。/legacy/** 只按原始相对路径跳转到固定教师站公开页面。
- POST /knowledge/courseware/upload 以 multipart 传 file、title 及可选 folderId、workId、keywords、legacyPath、onlineUrl、expectedSha256、cover。限 10 MB，正文支持 UTF-8 HTML 或 PDF，封面支持 PNG、JPEG、WebP。首次创建直接公开；重发保留原公开状态。跨摘要替换必须提交旧摘要，冲突后重读。先按 workId，再按 legacyPath，均未传才按目录和完整标题定位；同内容不跨作品合并。
- 新建作品以独立冻结主文件为根，仅保存课件当前指针，不写作品历史版。绑定原有成品时必须指定成品组编号，并与同根已冻结主文件摘要一致。既有版本和当前版不变，上传不改组标题。
- POST /knowledge/courseware/update 传 JSON workId 和待修改的 title、isPublic、folderId、keywords，显式改名修改作品标题；空字符串移回根目录。POST /knowledge/courseware/folder 传 name 及可选 id、parentId、sortOrder、outlineNodeId，未指定 id 时同级同名复用，不能移到自己的子目录。
- 成功响应含 code=200 和 data。业务冲突 code=409，禁止盲重试。私有对象留在原资产系统，不直接移除。撤下后公开列表、详情、文件、封面和原路径不可访问。
