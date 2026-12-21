# Agent Note: 液态楼层索引与跳转

Status: implemented

## Problem

标题下的总楼层数字占用阅读区，长主题缺少当前位置和直接跳楼入口。主题已按楼中楼分组，列表索引不能直接当作楼层号。

## Decision

删除标题下“xx个楼层”，底部中间加入主题材质的液态玻璃按钮，显示当前真实楼层/最高楼层，并用LogoYellow半透明进度填充。以实际可见内容更新当前位置，Boost不占楼层。点击后在底栏内联展开数字输入、滑动选择和明确跳转，通过横向动画挤出与恢复两侧按钮；不使用Material默认表单外观。

最高楼层使用highest_post_number，缺字段时退回最大已加载楼层/stream长度。索引使用主时间线可见帖子的真实Post.number；正文标题与摘要不作为楼层，[只读楼中楼](2026-10-10-reply-timeline-and-preview.md)不更新原帖阅读位置。楼层按钮复用LiquidButton的真实Backdrop材质，黄色填充在胶囊surface内绘制；底栏两侧16dp、组间8dp，写回复与点赞/Boost按内容撑开，中央占余量。窄屏、大字号或长楼层号时写回复仅显示笔图标，仍保留语义，索引数字可适度缩小。

阅读中段取顶部可见正文楼层。LazyColumn 的顶部 content padding 由固定标题栏覆盖，visibleItemsInfo 仍可能包含完全处于这段 padding 内的上一楼，计数只考虑 offset + size > 0 的条目；offset 为 0 的位置对应标题栏下的内容起点。跨页跳到 4 楼后不能被完全遮住的 3 楼覆盖计数，仍在内容区露出一部分的上一楼继续按真实可见位置计数。主列表已经不能继续向后滚动、末个已加载正文仍在视口中，且没有后续分页、初始或向后加载及错误时，计数显示最后可访问正文的真实编号。短帖到底后仍同时可见较早楼层，继续取顶部会出现末楼 #7 已展示而计数仍为 5/7；仅在完整末尾切换，向回滚动即恢复顶部可见楼层。缺号时不强行改成 highest_post_number，加载页的末尾也不能当作整个话题的末尾。

已加载楼层直接定位主时间线。最初方案将预览缓存目标直接纳入主列表，以省去额外读取并立即定位；这会把远处楼层接到旧列表后，缓存跳转和窗口合并现由[连续楼层窗口](../bug-fix/2026-10-11-topic-jump-window.md)部分取代：目标页及前后各一页组成新主窗口，边翻边补中间页。目标不存在、权限不足或网络失败保留当前内容并显示错误。未过期的跳转请求失败时，除了保留选楼面板的 jumpError，还通过既有 events 发送同一条短提示，由话题页面现有收集器显示 KudoToast；回复对象、解决方案或讨论预览入口未打开选楼面板时也能看到失败原因。每次失败均发事件，不依赖错误字符串变化；取消或过期请求不提示。跳转请求互斥/取消过期结果，不以网络加载或滑块预览上报阅读。

帖子 3109398 的 11、12 楼都显式回复 pub4hs 的 10 楼；2026-11-04 浏览器公开 GET /t/3109398.json 与 /t/3109398/10.json 均没有返回 10 楼，定向请求只返回其邻近楼层。服务端返回 200 不代表目标存在，不能把邻近楼层误作跳转成功，也不能据此确定删除或权限原因。旧实现虽然生成 jumpError，但选楼面板关闭时没有可见反馈。

请求有独立代次，较新跳转取消旧请求，刷新也取消跳转；合并窗口保留已加载帖子上的确认写入状态。targetRevision确保重复跳同一楼层仍重新定位，刷新读取最新目标。跳转加载、面板遮挡和目标定位之前暂停阅读，不给中间加载窗口计时。到达末尾时视口可能同时显示较早的正文，这些实际曝光仍按既有阅读规则计时。

resolveContext取消旧父链请求后发现已无缺失父楼层时，明确清空contextLoading和contextError；否则新窗口补齐父楼层后会残留旧请求的加载态。

## Existing note audit

已检索楼层、深链、楼中楼和阅读。[楼中楼](../../implemented/feature/2026-10-10-nested-replies.md)与[自动续载](../../implemented/feature/2026-10-10-topic-continuation.md)保持父链和分页契约；[阅读同步](../../implemented/bug-fix/2026-10-10-topic-reading-sync.md)保持实际曝光规则，弹窗和跳转加载期间暂停。[回应](../../implemented/feature/2026-10-09-topic-author-and-responses.md)保留点赞与长按。无完全吸收或过时提案。

## Alternatives considered

- 使用可见列表index作为楼层最简单，但标题项、隐藏楼层与楼中楼会使其错误，因此使用Post.number及服务端highest_post_number。
- 始终取顶部可见正文便于稳定表达阅读位置，但短帖到底仍会停在较早编号；完整末尾改取最后可访问正文。直接显示 highest_post_number 能保证末尾满进度，但删除或无权限的末楼会被误报，因此保留真实可见编号。
- 跳转时从头逐页加载可以复用现有more，但大主题请求过多，使用现有带楼层GET读取目标窗口。
- 只把 jumpError 展示在选楼表单中能让输入与错误集中，但回复对象等入口不会打开该表单，点击失败便无反馈；保留表单错误并复用应用既有短提示事件。自动跳到邻近可见楼层能让页面有所响应，但会把无关内容当成被回复内容，因此只在真实目标存在时定位。
- 全黄色按钮更醒目，但会压过正文，使用主题玻璃底与半透明黄色进度，文字跟随主题保证清晰。

## Verification

TopicFloorNavigationTest覆盖真实最高编号、已加载和重复目标零额外GET、刷新保留新目标、未加载楼中楼补父链、缺号/403保留内容、过期跳转不写回，以及跳转期间零阅读写入。父链加载态问题先复现断言失败（floor-context-repro.txt），修复后测试通过。

回复入口失败提示的两项 JVM 复现先因未收到事件失败（artifacts/reply-jump-error-repro-unit.txt），修复后 TopicFloorNavigationTest 共 14 项通过；覆盖 11、12 楼连续回复同一个不可访问的 10 楼、403、503、取消请求不提示及窗口和目标修订号保持不变。真机 ReplyJumpFailureUiTest 使用隔离的只读离线接口，经实际点击回复对象、TopicViewModel、事件收集器和系统 Toast 完成端到端检查：旧版失败（reply-jump-toast-repro-device-v2.txt），修复后通过（reply-jump-toast-fixed-device.txt），截图 reply-jump-failure-toast.png 确认中文错误可读、正文保留、选楼面板关闭。Debug / AndroidTest 构建通过，Lint 为 0 errors、60 个既有 warnings、1 hint（reply-jump-fixed-build.txt）。

PostReplyRecipientUiTest 新增已加载父楼层重复点击零请求、父帖仅在预览缓存时仍读取主窗口并检查最终视口。后者先复现 4 楼已在标题栏下显示、计数却被遮住的 3 楼覆盖（reply-jump-counter-repro-device.txt）；修复后截图 reply-recipient-cross-page-arrival.png 同时显示 #4 与 4/50。正文滚动需要等下一次布局再开始，测试等待实际定位完成，而非点击返回即断言。回复对象、失败提示及完整楼层导航共 21 项真机用例通过（reply-jump-final-device.txt），覆盖前后分页、短帖末尾、回滚、选楼错误、阅读暂停和窄屏；加上本轮正文与设备头部回归，共 30 个不同真机用例通过。签名一致后以 install -r 覆盖 3002 / 0.3.1-dev，firstInstallTime 保持 2026-10-23 14:55:34，未卸载或清数据。

真机夹具验证数字范围、滑块预览零跳转、首末楼、重复跳转、楼中楼定位、失败保留、面板和加载期间阅读暂停。280dp/130%深色字号下检查三种玻璃材质的按钮间距、完整数字和拖动关闭；相关自动续载、阅读、Boost、楼中楼和液态按钮用例回归通过。测试只使用离线内容与本地回调。

短帖末尾计数的三项复现测试先在修复前 Debug 上失败（artifacts/topic-bottom-counter-repro-device.txt）：已展示末楼仍不显示 7/7、不可访问末楼时不显示 6/7，以及分页结束后不切换最后可访问编号。修复后 TopicFloorNavigationUiTest 与 TopicContinuationUiTest 共16项真机测试通过（artifacts/topic-bottom-counter-device-tests.txt），覆盖到底后回滚、向后分页待加载/失败、缺号末楼、远距离跳楼、向前续载和阅读暂停；截图 artifacts/floor-short-topic-bottom.png 确认同时可见 #5–#7 时显示 7/7。签名一致后使用 adb install -r 覆盖 Debug，保留设备数据。

最终59项相关JVM测试通过，Debug Lint无错误（30项既有警告、1项hint）。本批40项不同真机用例通过：回复/表单8项、楼层/续载/阅读/Boost/楼中楼/材质25项、作者/回应/更多7项；其中最初三个旧夹具断言或尾部视口假设失败，适配新入口与实际曝光后分别重跑通过。实际触摸滑块验证和首楼按钮通过（floor-drag-device.txt），浅色进度/跳楼弹窗、三种深色窄屏材质截图分别存于artifacts/floor-*.png。测试版以install -r覆盖安装，未清理账号数据，未向真实社区发送测试内容。

## Far jump continuation

此前在应用内跳转后仅选择目标后方的缺失ID，避免后续加载首批帖子使视口退回二十多楼；初始深链仍沿旧顺序恢复首楼。该单向特例现由[连续楼层窗口](../bug-fix/2026-10-11-topic-jump-window.md)的双向stream边界分页取代，首楼仍单独保留 pinnedOriginal，前插分页保持可见楼层位置。

## Consequences


楼层水印按最新界面要求使用 # 前缀、11sp 常规字重和12%前景色，独立叠放于整条回复最右上角，距顶2dp/右4dp，不受正文16dp padding影响。此前大号加粗且无前缀便于快速定位，但过于醒目，用户要求恢复为不起眼的水印。TopicReadingUiTest 真机验证外层边缘位置、字号及字重，8项阅读相关用例通过（artifacts/floor-window-final-device-20261011.txt）。

删除或不可见楼层会造成楼层编号空洞，按网站真实号码显示且明确反馈不可达；末楼不可访问时允许出现 6/7 这样的真实编号。长文当前位置表示当前可见楼层，完整末尾表示最后可访问楼层，不替代实际曝光计时，也不表示整篇已读完。

楼层跳转使用底部栏内联展开：展开时以同一 Backdrop 液态容器显示可拖动滑块、可编辑楼层数字和动作按钮，回复与回应/Boost 两侧控件通过横向动画退出。所选楼层与展开时相同显示关闭图标，点击收起并隐藏键盘，不调用跳转；目标改变才显示确认，改回起始楼层恢复关闭，非法输入仍禁用确认。确认定位完成后自动恢复原底栏；系统返回键只收起选择器并隐藏键盘，左上角顶栏返回不受选择器展开冻结而直接退出帖子。楼层表单不创建弹窗窗口，阅读状态仍在展开、加载和定位期间暂停。

滑块复用 Backdrop 官方 catalog 的 `LiquidSlider`，轨道强调色采用 `LogoYellow`。楼层输入按最高楼层的位数测量宽度，保留总楼层与48dp确认按钮，滑块通过 weight 占满剩余空间；不再给数字区域固定140dp最大布局宽度。轨道整行48dp可点击，拖动保留官方液态镜片。单楼层话题使用有限动画范围，定位期间禁用触摸和语义调整。内联表单不参与模态窗口的语义和焦点屏蔽，否则会阻断输入与错误提示；正文曝光仍在编辑期间暂停。

镜片和填充条使用0..1连续位置，拖动立即更新，不等待父层取整后的楼层号回传。父层整数只用于文本和目标，拖动时不覆盖本地连续值；松手通过交互修订号对齐实际所选楼层。动画对象不依赖轨道宽度，最新宽度只参与位移换算；新范围创建新动画实例时，手势协程也绑定该实例，避免保留旧闭包。

## Inline control verification

`TopicFloorNavigationUiTest` 继续覆盖滑块预览、输入校验、远距离定位、定位失败保留表单、阅读暂停和窄屏大字号；新增断言展开态隐藏 `topic-reply` 与 `topic-actions`，确认后恢复，并使用返回键验证内联控件关闭。

内联编辑期间底栏使用 IME inset 避让数字键盘，确认成功后收起键盘并恢复原底栏。`TopicFloorKeyboardUiTest` 在实际 edge-to-edge / adjustResize 窗口下先复现确认按钮被键盘遮挡（artifacts/floor-keyboard-repro-device.txt），修复后需保持输入与确认均在键盘上方。滑块当前值通过 rememberUpdatedState 参与观察，拖动累计保留连续浮点值，避免整楼取整丢失位移或输入变化后镜片停在旧位置。

2026-10-13：19项相关JVM测试通过；楼层导航、续载及键盘共17项不同真机用例通过（artifacts/floor-inline-final-device.txt 中16项，键盘用例修正短帖尾部计数假设后在 floor-keyboard-final-device.txt 单独通过）。覆盖黄色轨道像素、滑块余量宽度、触摸拖动与点击、输入同步、失败保留、前后分页和阅读暂停，以及键盘上方确认与恢复两侧按钮。已查看离线夹具浅色、深色窄屏及键盘截图 floor-inline-*.png。Debug、AndroidTest与Lint通过，Lint为0错误、43警告、1提示；以真机相同的0.2.2-dev / 2005及相同签名通过install -r覆盖，未卸载或清数据。

关闭动作的两项旧版复现失败（artifacts/floor-motion-repro-device-v2.txt），修复后FloorSelectorActionsUiTest两项真机通过（artifacts/floor-actions-device.txt）：未修改直接关闭零跳转、修改再改回恢复关闭零跳转。与系统返回共用关闭路径，保留键盘收起。

连续拖动先复现约40px移动但轨道边缘330→330px（artifacts/floor-motion-repro-device-v2.txt）。FloorSelectorMotionUiTest三项真机通过（artifacts/floor-motion-fixed-device-v2.txt）：同一整楼内也更新实际绘制、2/3/5/100000楼在4/8/16ms输入期间双向逐帧跟随、轨道点击和输入同步及单楼层有限值。

（PR #14）滑块的点按、拖动和绘制共用中心行程。静止镜片最宽 40dp，按下放大至 1.5 倍时最多使用约一半的轨道宽度。中心行程从按下镜片的半宽开始，到距尾端同样的半宽结束。固定给两端各留 30dp 能保证宽轨道的端点完整，但会耗尽 50dp 窄轨道的行程。根据轨道缩窄镜片后仍可点选中间值，快速拖动的横向拉伸也受离近端的可用空间约束。楼层导航与网络管理页共用这套尺寸和手势。测试覆盖普通轨道的端点与逐帧拖动，以及 50dp 轨道的首、中、尾点击和从末端拖回中间。RTL 设备和触摸用例待实机验证。

2026-12-14：修正 review #14-2 遗留的两端外露。黄色填充由 `pressedHalf + effectiveTrack * progress` 从 x=0 起画，而静止镜片半宽 20dp、按下半宽 30dp，差值 10dp 在最小位置露成拇指左侧的黄线、在最大位置露成拇指右侧的灰轨。灰轨与黄色填充改为共用轨道绘制区间：`railInset = pressedHalf − 静止镜片半宽`（40dp 镜片下两端各内缩 10dp，窄轨道按缩窄后的镜片等比例缩小），灰轨与黄线都画在 `[railInset, width − railInset]` 内，黄线宽 `railWidth · progress`。最小位置黄线宽 0；最大位置黄线铺满轨道且轨道末端正好是静止镜片的外缘；任意位置黄线右缘与镜片中心差 `thumbWidth · (progress − 0.5)`，始终落在镜片覆盖范围内，接缝不外露。手势、点按映射、镜片行程与按下放大限幅均不变，楼层导航与网络管理页三处滑块同时生效。`FloorSelectorMotionUiTest` 新增最小位置无黄色像素、最大位置镜片右侧无轨道像素的断言；本机无 SDK 未执行 androidTest，真机验证待补。

2026-12-14：轨道点击（含首尾端点）此前会瞬移到目标楼层：点击回调先调用 `animateToValue` 再推进交互修订号并回写父层，父层重组尚未发生时 `snapshotFlow` 先读到旧值、以新修订号重启动画，随后父层新值到达又被 `updateValue` 直接 snap，结果动画被两次覆盖。现改为点击回调只回写目标值，父层重组后的外部值变化统一改为 `animatePressedValue` 弹性收拢（不再 `updateValue` 瞬移），并去掉点击回调里的修订号推进与直接 `animateToValue`，消除旧值抢先触发；手动输入与无障碍 `setProgress` 走同一路径。`FloorSelectorMotionUiTest` 新增 `endpointTapGlidesToTheSelectedFloorInsteadOfSnapping`，在暂停时钟下逐帧采样点击末端后的镜片位置，断言经过中间位置而非直接跳到端点；本机无 SDK 未执行 androidTest，真机验证待补。

2026-12-14：黄色填充此前画在 `railInset = pressedHalf − 静止镜片半宽` 的区间，首尾对齐的是静止镜片外缘（中心 ±20dp），不是镜片中心；标准滑块语义要求 progress 0/1 时填充首尾落在镜片中心。现将黄线与灰轨拆成两个绘制层：灰轨仍用 `railInset` 区间覆盖两端，黄线改用 `fillInset = pressedHalf`，宽度 `constraints.maxWidth × progress`；容器从 `railInset` 收窄到 `pressedHalf` 后 `maxWidth` 自动等于 `effectiveTrack`，无需另算。progress=0 时黄线宽 0、起点即镜片中心；progress=1 时终点 `pressedHalf + effectiveTrack = trackWidth − pressedHalf` 正好是镜片中心。镜片外缘仍等于 `railInset`，端点处静止镜片继续盖住灰轨两端，不重新引入灰轨外露。手势映射、镜片行程、按下放大与 RTL 均未变。静止镜片遮住其下的黄色填充，`FloorSelectorMotionUiTest` 用填充层的布局边界判断终点与镜片中心是否对齐，并在黑色背景的整张截图上检查镜片外侧的漏色。触摸和像素用例待实机验证。

2026-12-14：上述改动在真机上把灰轨露了出来。黄线内缩改到 `pressedHalf`（40dp 镜片下 30dp）后，灰轨仍留在 `railInset`（10dp），两端各多出 20dp 灰轨，这段完全依赖静止镜片不透明来遮挡。按下拖动时 `onDrawSurface` 的白色 alpha 随 `pressProgress` 掉到 0，镜片变成透明玻璃，20dp 灰轨整段透出成一条清晰灰线；松手结算时 `layerBlock` 的 `stretch` 把 `scaleX` 压到最低约 0.83 倍，镜片瞬时只有 33dp 宽，端点也会露出约 3.5dp；浅色材质下镜片边缘的阴影与抗锯齿还会补一条 1–2px 灰边。此前黄线同样画在 `railInset`、与灰轨完全同区间，所以不存在这个差值，属于该次改动引入的回归。现让灰轨也使用 `fillInset`，两者共用 `[pressedHalf, width − pressedHalf]`，几何上不再有填充之外的轨道，也就不再依赖镜片遮挡；代价是端点处镜片中心对齐轨道端点、镜片有一半悬在轨道外，不再满足「端点镜片完全嵌在轨道内」。删除随之失效的 `railInset`，灰轨加 `liquid-slider-rail` 测试钩子，`FloorSelectorMotionUiTest` 在最小/最大位置分别断言灰轨与填充的起点、终点相差不超过 2dp，用布局边界锁住同区间这一事实。本机无 SDK，androidTest 与三种材质下的端点观感待真机验证。

2026-12-21：楼层选择器是不带遮罩的内联展开层，不再按模态弹窗冻结顶栏。`TopicTopBar` 增加独立 `backEnabled` 参数，`TopicScreen` 用 `backEnabled = !modalShowing` 传入并让点击先收起键盘再执行退出回调；作者、关注、更多仍在选择器展开期间按 `!showing` 禁用。系统返回键保持原 `BackHandler(enabled = floorShowing && !state.jumping) { closeFloor() }`（历史来自旧模态弹窗语义，展开时先收起选择器），仅左上角返回直接退出帖子。滑块轨道改为固定区间：`LiquidSlider` 新增 `trackEndInsetFraction`（默认 0.5 使端点落在静止按钮中心），楼层栏与网络管理页滑块均传 0.3；轨道与填充共用固定区间 `[18dp, W − 18dp]`（内缩量为按住按钮宽 60dp 的 0.3），不随 `pressProgress` 变化，填充宽恒为区间宽 × progress，不再要求滑动中填充右缘贴按钮中心。静止时两端点位于静止按钮（40dp）内 8dp，按住时距按住按钮（60dp）内缘 18dp（同时为静止按钮宽的 0.2、按住按钮宽的 0.3，两态观感均衡）；曾用 0.2（12dp），静止态距静止按钮内缘仅 2dp 显得贴边。核查 Flutter / Material 3 / HIG 均无黄金分割规范，φ 的 0.382 取法（约 23dp）会超出静止按钮，不作为依据；允许按住的按钮覆盖输入框，静止按钮不覆盖输入框。楼层胶囊 `contentPadding` 保持原 8dp，不再为按住态缩短右侧空间。曾考虑按住外伸到按钮外及胶囊上层 overlay，因 `drawBackdrop` 对整行内容 `clip = true`、需外提状态并重建材质采样而放弃。`FloorSelectorMotionUiTest` 用 `floorSliderKeepsFixedTrackSpanInsideThumbAtBothEnds` 验证静止/按住轨道左右端点固定为 18dp 内缩、最高楼填充到达固定右端、按住端点在按压按钮内 0.3、静止按钮包住轨道端点；`TopicFloorNavigationUiTest` 新增 `topBarBackExitsTopicWhileFloorSelectorIsExpanded` 验证展开时返回可点并触发退出回调、其他顶栏按钮仍禁用。本机无 Android SDK，编译与真机验证待补。
