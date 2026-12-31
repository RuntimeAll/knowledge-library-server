# PRD-115-01 个人资料文件与可编辑笔迹同步

关联业务记录 NO.225。

本轮教师端与 iPad 共用当前登录人的私人空间。仅开放鉴权后的内部接口。所有上传文件通过服务端校验和转发，禁止将个人正文或预览加入公共成品库。

## 共同约定

统一前缀为 `/knowledge/personal-library`。使用备课帮登录态和 `knowledge:question:list` 权限，由服务端按用户 ID 获取空间。书架成员另外检查成品查询、资产下载以及实际渲染件权限。响应 JSON 使用若依 code、msg、data，HTTP 成功时也需检查业务码。下载成功直接返回字节。403 核对角色或当前空间，404 核对归属和实际 ID，409 先刷新并保留本地待处理内容，400 核对参数，413 核对大小。

公共写字段为 spaceId、deviceId、opId。新请求每次创建惟一 opId。响应不确定时重传同一操作、同一设备和相同有效字段，改内容不得沿用旧操作号。Receipt 是按动作返回的精简回执，未填值可省略。ID、版本、修订、字节数和 seq 使用字符串，分段序号与 partSize 使用整数。请求中的问号代表可选，显式 null 与省略对移动和答案并发检查有不同语义。写入时按空间加锁，在同一事务中保存回执和变更。

## 个人空间

先取 bootstrap，再按 spaceId 获取 manifest。变更检测目前比较 seq，变更后拉回完整元数据，nextPageToken 为空。对应文件、正文和附件独立下载。回收站条目由 trashedAt 识别。usage 包括已封存文件，quotaBytes 可空，trashBytes 只计所有关联均已回收的文件。

| 方法与相对路径 | 用途 | 请求 | 返回 |
|---|---|---|---|
| POST `/bootstrap` | 按登录用户取得已有个人空间，首次调用只建空空间。 | deviceId, clientVersion | spaceId, seq |
| GET `/manifest` | 按空间读目录、文件、版次和手稿元数据，不传正文。 | spaceId | snapshotSeq, seq, folders, items, editions, drafts |
| GET `/changes` | 比较序列号，refresh 为 true 时取完整 manifest。 | spaceId, after | spaceId, seq, refresh |
| GET `/trash` | 返回本人回收目录、文件和手稿。 | 无 | Snapshot |
| GET `/usage` | 按空间内完成上传的字节计量，引用重用不重复计。 | 无 | usedBytes, quotaBytes?, trashBytes |

## 本人收件箱

PRD-115-31、32、33 共用已有个人空间。新增内部接口与已有个人资料使用相同的登录权限、空间归属和 JSON 包装。所有收件记录在 kb_personal_record 的 inbox 种类内保存。文件继续使用已有私有分段和 kb_personal_ref。没有新增表，也不迁移历史个人资料。

| 方法与相对路径 | 输入 | 返回 |
|---|---|---|
| POST `/inbox` | 公共写字段、workKey、taskId、resultId、channel、channelReceipt?、sourceVersion、suggestedPath?、mode、itemId、editionId、title、typeCode、baseEditionId?、baseSetId?、main、answer?、analysis?、attachments? | Receipt，含 deliveryId、resultId、status、rowVersion、itemId、editionId、answerSetId? |
| GET `/inbox` | spaceId，status?，resultId?，pageNum 默认 1，pageSize 默认 50、上限 100 | spaceId、rows、total、pageNum、pageSize。按变更序倒排，缺省返回全部状态 |
| POST `/inbox/{deliveryId}/actions` | 公共写字段、action、baseRowVersion、folderId? | Receipt，另含实际保存目录 folderId，根目录时省略 |
| GET `/inbox/{deliveryId}/files/{slot}` | spaceId、交付号、部件 | 本人私有文件流及 X-Content-SHA256，禁止缓存，主动内容以附件下载 |

同一空间用稳定业务结果号 resultId 去重。workKey 对应固定 itemId，文件名、标题和摘要均不用于猜测作品。channel 取 CODEX 或 FEISHU，渠道转发须沿用原 resultId、作品、版本、目标、文件身份，使用新的 opId。重复投递只追记来源 channels 和 origins，同一结果对应异件返回 409。收件操作重放时返回当前状态。网络中断时可按 resultId 对账，未确认请求保留原字段和原操作号重试。

上传沿用本人 uploads。每个部件传 blobId、sha256、fileName?，须已完成封存，PDF 使用 PDF 用途，其他文件使用 ASSET。标题、作品号、任务号和结果号最多 256 字符，来源版本最多 128 字符，建议路径和渠道回执最多 512 字符。文件名不得带目录。main 为 MAIN，答案为 ANSWER_ONLY，解析为 ANSWER_INLINE，最多 16 个附加文件按 ATTACHMENT_1 起编号。仅 PDF 题面可附答案和解析。收件行的 files 提供 slot、blobId、sha256、size、mimeType、fileName。文件已关联时沿用原对象，不重复计量。

CREATE 使用新 itemId、editionId。APPEND 指向原 itemId 与 baseEditionId，另给新 editionId。REPAIR 明确传 baseSetId（首次为 null），editionId 与 baseEditionId 一致，提交原题面和要更新的答案或解析。已有配套的更新绑定先前的 answerSetId。本人既有 IPAD、WEB 和已加入的书架 PDF 也可修订私人配套。已授权的公共主件仅传 sha256，blobId 为空，沿用原 memberId，投递、下载、采纳时重验书架权限。仅 CODEX 私件支持新增正文版本。待收阶段预留配套号，允许将后续交付关联到尚未采纳的前版。前版尚未保存、目标已回收、已换版或旧配套已变化时，不采纳更新，保留待收记录。仅替换指定部件，保留其他附件和原手稿。源版本 sourceVersion 与归档后的 versionLabel 分开。

READ 只标记已读。IGNORE 将 PENDING 收起至 IGNORED，RESTORE 将 IGNORED 找回到 PENDING。SAVE 只采纳 PENDING，首次选择 folderId，空值表示根目录。更新只追加版次或修订对应配套，不能指定新目录。已保存后再点保存，返回首次去向。待收或忽略不触发历史版本清理，文件由收件引用保护。采纳在同一所有者事务内转接到版次并释放收件引用。保存后的旧收件下载链接须重新核对本人资料、版次、部件与当前摘要，回收或已替换后不提供原文。未归档笔迹由客户端本机暂存，保存成功后再走既有草稿同步。

GET `/manifest` 与 `/trash` 传 inboxProtocol=1 可见已保存的 FILE 和附件。缺省不投影这些新增格式，旧客户端不会见到待收、忽略项。已保存 PDF 保持原个人版次协议。GET `/shelf` 增加 updatedAt，供公共空间按原作品更新时间排序。

## 目录与文件

目录动作包括 folder.create、folder.generate、folder.rename、folder.move、folder.trash、folder.restore。生成目录传已确认教材 outlineId，可传 parentId。默认学科、册次及大纲节点，资料类型仅作标签。文件使用 item.update、item.trash、item.restore，手稿可执行 draft.trash、draft.restore。修改与回收动作需传对应 ID 和 baseRowVersion。keepContents=true 时只回收当前目录并提升其直接内容，默认连同内容回收。恢复须从同批回收根节点发起。

文件 source 取 WEB 或 IPAD，私人 PDF 另支持 CODEX。format 为 PDF 时必须提供独立 editionId 和已上传的 PDF blobId。纯 NOTE 不设置这两个值。typeCode 支持讲义、练习、试卷、笔记、其他。移动目录或文件时传 parentId 或 folderId，显式 null 表示根目录。收藏与续写指针为 favorite、lastDraftId。书架通过 from-product 按授权成员引用，同一成品同一版次不重复加入。旧协议支持 PDF 与原生笔记。启用收件协议后可读取已保存的 FILE 文件。

| 方法与相对路径 | 用途 | 请求 | 返回 |
|---|---|---|---|
| GET `/outlines` | 查询已确认教材大纲。 | pageNum?, pageSize?, title? | total, rows |
| POST `/operations` | 维护目录、文件标签、移动、软删除和按组恢复。 | 公共写字段, action, 对应操作字段 | Receipt |
| POST `/items` | 创建私人 NOTE 或带底稿的 PDF。 | 公共写字段, itemId, title, folderId?, typeCode, source, format, editionId?, blobId? | Receipt |
| POST `/items/from-product` | 按授权引用书架成品指定版次和可读答案。 | 公共写字段, workId, workVersionId, mainMemberId, folderId?, typeCode? | Receipt 含 itemId, editionId |

## 私人 PDF 版次

先使用本人备课帮登录态。制作端在当前教师自己的空间写入，账号由登录身份决定，不接受手机号或另一个归属人作为路由条件。制作端不得以管理员身份代发到公共成品库。CODEX 仅是私人 PDF 的来源标记，不代表额外权限。

| 方法与相对路径 | 用途 | 请求 | 返回 |
|---|---|---|---|
| POST `/items/{itemId}/editions` | 在已存在的私人 PDF 上追加一版 | 公共写字段、baseEditionId、editionId、blobId | itemId、editionId、previousEditionId、versionLabel、opId、spaceId、seq |

1. 对每版的原始 PDF 使用普通分段上传，purpose 为 PDF，取已完成的 blobId。第一版调用 POST /items，传 spaceId、deviceId、opId、itemId、editionId、blobId、title、folderId、typeCode、format=PDF、source=CODEX。folderId 在根目录时传 null。创建回执中的 itemId 及 editionId 必须与传入值一致，versionLabel 为 V1。
2. 再次更新必须明确指定同一个 itemId，baseEditionId 传该文件现有 latestEditionId，editionId 使用新的 ID。服务器在本人的空间内核对底稿、归属、文件格式和起点版本，再写入新版本和新指针。无论同名或同内容，不能用名称和摘要推断目标文件。已确认的相同内容允许显式创建新版本，同一空间的字节不重复计量。
3. 追加版号依次为 V2、V3、V4。旧客户端的私人 v1 可以作为 V2 起点。manifest.editions[] 中 previousEditionId 指向上一个版次，files 只有该版 MAIN，answerSetId 为空。旧稿 lastDraftId 及其答案保持原状。新版的答案需另行明确关联到该版，旧记录不随新内容自动改变。
4. 网络断线重试交回同一设备、请求和 opId，即使更新到后续版，重放仍返回原回执，不创建新版本。过期 base、复用其他版 ID、文件已回收或上传用途不符返回 409。账号空间错误返回 403，其他空间的文件对此用户不可见。PRODUCT 原件不能用此接口更新，需从授权书架按作品和具体版次重新加入，本人目录只复用同一份文件。


## 副本与答案

创建副本指定原文件 sourceItemId 和新 itemId。PDF 额外指定原 sourceEditionId 及新 editionId。纯笔记两者均为空。建议 opId 使用 copy- 加新 itemId，可带明确的 baseSetId 防止离线时复制到变化后的答案。服务端复制底稿引用及同版配套，保留 copiedFrom 来源。副本拥有独立 itemId 和独立答案集合，原件回收不影响它。原件正文、插页、附图、预览和续写指针均不继承，客户端可另建空白手稿。

手动维护答案时必须传当前 baseSetId，首次明确传 null。answers 为最多两条记录的数组，每条包含 slot、itemId、editionId。完整答案使用 ANSWER_INLINE，纯答案使用 ANSWER_ONLY，各最多一个，空数组解除绑定。每次生成独立 answerSetId，跨账号、跨版次错误关联和过期请求将被拒绝。配套文件回收后停止通过答案入口下载，恢复后可重新打开。书架原始成员仍保留授权引用。

| 方法与相对路径 | 用途 | 请求 | 返回 |
|---|---|---|---|
| POST `/items/copy` | 从同账号指定版次建立独立干净文件，保留配套答案。 | 公共写字段, sourceItemId, sourceEditionId?, itemId, editionId?, title, folderId?, source, baseSetId? | Receipt 含 itemId 与可选 editionId, answerSetId |
| POST `/editions/{edition}/answers` | 替换指定版次的答案绑定，校验本人文件与版次。 | 公共写字段, baseSetId, answers | Receipt 含 editionId, answerSetId |

## 手稿与预览

创建原稿使用 isPrimary=true，同一文件同一版次只复用已有在用原稿。冲突分支使用 isPrimary=false、selectOnCreate=false，不抢走续写指针。初始 baseRevision 为字符串 0，提交后按回执推进。manifest.format 为 mobile-ink、version 为 1.0，body.blobId 指向 BODY，assets 中的每项有不带路径的唯一 name 和 ASSET blobId。允许纸张元数据，原生正文由客户端负责解码验证。客户端新上传的正文与附件同时携带 size 和 sha256 便于接收端复核。

previewBlobId 指向已完成的 PREVIEW。未生成时仍可先提交可编辑数据，当前稿的旧预览随新修订清空。之后 PUT 仅能补同修订的空预览或重复相同值，旧修订补传不改变当前预览。409 表示状态变化或引用不符，先核对版本和冲突，不能覆盖原稿。

| 方法与相对路径 | 用途 | 请求 | 返回 |
|---|---|---|---|
| POST `/drafts` | 建立指定版次的原稿或分支，已存在的原稿返回已有 ID。 | 公共写字段, draftId, itemId, editionId?, label, isPrimary, selectOnCreate? | Receipt 含 draftId, headRevision |
| POST `/drafts/{id}/revisions` | 校验并登记可编辑原稿清单，可同时关联预览。 | 公共写字段, baseRevision, manifest, previewBlobId? | Receipt 含 revision, headRevision |
| GET `/drafts/{id}/revisions/{rev}` | 精确读取指定不可变修订的清单与已附加的预览。 | 路径 id, rev | draftId, revision, manifest, previewBlobId? |
| PUT `/drafts/{id}/revisions/{rev}/preview` | 只补传对应修订的预览，不回拨最新稿。 | spaceId, previewBlobId | revision, previewBlobId, headRevision, seq |

## 分段与下载

purpose 仅接受 PDF、BODY、ASSET、PREVIEW。上传时先报整件小写 SHA-256、size 和 MIME。按 1 MiB 分段，从 0 开始 PUT，可按 receivedParts 续传，末段按实际长度。分段相同内容可重放，异值拒绝。complete 校验全件后返回 blobId，初始上传已经完整时可以直接使用。未关联文件不可直接下载。PRIVATE 资料底稿和答案优先使用 edition + slot，MAIN 为题面。下载需复核 X-Content-SHA256 与清单摘要。

| 方法与相对路径 | 用途 | 请求 | 返回 |
|---|---|---|---|
| POST `/uploads` | 开启或恢复上传，按本人、用途及内容摘要复用。 | 公共写字段, purpose, sha256, size, mimeType | Receipt 含 uploadId, partSize, receivedParts, blobId? |
| PUT `/uploads/{id}/parts/{n}` | 按 0 起始的分段号传输原始字节。 | application/octet-stream | part, sha256 |
| POST `/uploads/{id}/complete` | 核对全部分段与文件大小和摘要，再封存。 | spaceId | blobId, size, sha256 |
| GET `/files/{blob}` | 下载本人空间已关联的正文、附件或预览。 | 路径 blob | 原始字节与 X-Content-SHA256 |
| GET `/editions/{edition}/files/{slot}` | 核对当前持有者与所引版次后下载底稿或答案。 | 路径 edition, slot | 原始字节与 X-Content-SHA256 |

## 数据保护与回退

发布前复核现有表及配置。全新环境单独审核应用 `sql/knowledge-personal-library-20261223.sql`，仅新增七张 kb_personal_ 表，服务启动不自动执行。已存在的表必须核对定义，不依赖 IF NOT EXISTS 判断兼容性。存储前缀和桶沿用知识库既有配置，分段写入 personal 子目录，每个对象使用私有 ACL。

恢复旧版本服务前，先停止新客户端提交并确认待上传数据留存。保留已写入的库表、对象版本、授权及密钥配置，禁止将旧版不认识的新资料当作空库删除。恢复后核对同账户同一文件和最近修订。

## 第 73 版按书架路径加入

沿用 R3、原七张个人空间表和个人空间写事务。服务端维护来源版本、目录引用和权限，个人账号维护自己的资料、类型和稿件。只向后兼容地增加内部读取和写入选项，既有客户端仍可显式指定主件和目标目录。

- `GET /knowledge/personal-library/shelf?pageNum=1&pageSize=100` 要求个人库、书架列表、资料查询及文件下载权限。分页返回作品 ID、当前版、资料类型、有序来源节点、可用版本 ID、当前版完整答案与纯答案标志，以及不可加入的原因。浏览不创建个人记录。
- `POST /knowledge/personal-library/items/from-product` 在原有 spaceId、deviceId、opId 外提交 workId、workVersionId、followShelf 为 true。自动模式不传文件夹、类别或主件。服务端再次验证版本、成员和访问权限。若已更新则刷新。在一次写入中补齐实际路径和可用 PDF 版本，回答文件按对应主件绑定。请求原样重试保留 opId。
- 教材节点按学科、大纲和节点来源标识复用。只建立所需分支，多章取共同祖先，不推测章节。所有课程范围都缺失的可读 PDF 归到「未分类」。资料类型用于筛选，不生成目录。回收条目需先恢复。再次加入不挪动老师的资料，保留原位置、标签、手写和已手工维护的答案。
- 返回 itemId、editionId 和归属目录。客户端刷新本人清单，按 folderId 定位，打开或主动下载时才取正文。其他账号不能通过这些标识读取本人资料。书架文件后续下载仍执行原有权限和摘要检查。

## R4 同版交付和回收

| 方法与相对路径 | 用途 | 请求 | 返回 |
|---|---|---|---|
| POST `/bundles` | 三件封存后按账号及 opId 一起写入 | 公共写字段、itemId、editionId、mode、baseEditionId、baseSetId、main、answer、analysis，首次含 title、typeCode、folderId | Receipt 含版次和 answerSetId |
| GET `/retention` | 只读预估，不登记可写设备 | spaceId、itemId | 各版号、原因、待确认设备数、期限、可释放的独占 PDF 字节预估 |
| POST `/retention` | 释放写入权、恢复或重新登记 | 公共写字段、editionId、baseRowVersion、action 取 ACK、RESTORE 或 CLAIM | Receipt |

制作端 CREATE 首次交付，APPEND 指定先前最新版，REPAIR 的 baseEditionId 等于目标 editionId，须匹配原答案集。每个部件传 blobId 和 sha256。仅限本人已完成的 PDF。三件在同一数据库事务写入，独立的上传分片不代表成功发布。角色 MAIN 为题面、ANSWER_ONLY 为答案、ANSWER_INLINE 为解析。副本引用不可变内容并建立自己的当前版引用。保留自动配套时传当前资料 ID、当前版次及原有角色。手选关联照旧。原自动配套仅在精确匹配制作端标识、归属和内容且无独立操作时折叠显示，未做批量删除。

清单可带 deviceId，返回 retentionProtocol 1。下载文件可带 deviceId，制作端和只读查看使用 readOnly=true。旧端未标设备的正文下载按可能离线处理。稿件 manifest 的 contentState 取 EDITED、EMPTY、CLEARED、UNKNOWN，只有明确清空才可将已编辑改回可清理状态。日常版本提交不要求预览 PDF。客户端须保存未确认队列，410 时保留待恢复手稿。

回收基于既有七张表。保留所有编辑稿以及两份最新已确认空白稿。CANDIDATE 等设备主动 ACK，RECYCLED 可恢复 30 天，PURGED 仅留标识与摘要。用户主动恢复后临时保护 30 天。物理回收默认关闭，knowledge.personal-library.expiry-enabled 和 knowledge.personal-library.backup-ready 均启用才执行。先审查只读报告和备份。未完成上传、旧预览、未迁移版本及其他引用不做批量清理。对象分片逐一核验成功才扣用量。

## 第 79 版手动回收与清空

沿用 POST `/retention` 和本人空间的写入锁。以下写操作都传 spaceId、deviceId、opId。编号、行版本和清单序号均为字符串。重复发送相同请求使用原 opId。清单变化返回 409，重新读取和确认后再操作，禁止自动换序号重试。

- TRASH 传确认时的 baseSeq、editionId、baseRowVersion。保留当前版和最后可用版。指定历史版及其有效手稿一并回收，手稿无法继续写入，其他版本和副本不动。手动回收的版本显示 RECYCLED，报告原因为 MANUAL，等待主动恢复或清空。个人书架引用的删除不改动公共原件。
- RESTORE 沿用 editionId、baseRowVersion。恢复同批手稿，单独提前删除的手稿保持原状态。
- EMPTY_TRASH 仅传公共写字段、action 和确认时的 baseSeq，回执含 spaceId、opId、seq。当前个人空间回收站内的目录、资料、手稿与已回收版本从清单移除，无法恢复。只保留防止旧端重用的记录标识、引入历史和幂等回执。仍依赖被移除公共来源鉴权的其他资料会阻止清空，需先解除关联。
- 不自动执行清空。独占上传解除引用后进入既有延迟回收机制，含明确删除手稿的预览。引用检查、保护期、备份与回收开关及对象核验仍生效，手动清空后立即返还独占文件额度。相同内容再次上传或重新引用须重新核算额度，自动回收仍按原策略计费。
