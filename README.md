# Word 模板 → PDF 生成组件（Java）

[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

## 项目介绍

一个轻量、可嵌入的 Java 组件：**给它一份带 `${占位符}` 的 Word（`.docx`）模板和一份数据，它替你填好并导出排版完整的 PDF**。

它解决"固定版式、批量出单"的需求——提单、合同、发票、报表、证书、审批单等：版式由美工在 Word 里做好，数据由系统填充，明细行数不固定。组件负责占位符替换、表格行扩展、自动分页、转 PDF，并可叠加水印、电子印章和 PDF 数字签名。

特点：

- **纯 Java、零外部软件**：默认用 docx4j + FOP 转 PDF，服务器/容器里不用装 Word 或 LibreOffice；只用开源库（POI / docx4j / PDFBox / BouncyCastle），不含任何商业组件
- **保真**：保留模板的字体、字号、颜色、手动换行；中文字体自动映射，避免乱码/方框
- **功能全**：PDF 合并、水印、图片章、PKI 数字签名一应俱全
- **易接入**：核心入口 `WordToPdfGenerator.generate(...)` 一行调用；数据支持 `Map`、JSON、Java Bean

处理流程：

```
.docx 模板（含 ${字段}） + 数据（Map / JSON / Bean）
        │  ① 占位符替换（跨 Run、表格、页眉页脚）
        │  ② List 数据自动扩展表格行
        ▼
.docx（已填充） ── ③ 纯 Java 转 PDF（自动分页）──▶ .pdf
        │  ④ 水印 / 图片章
        │  ⑤ 数字签名（可选，必须最后一步）
        ▼
    最终 .pdf
```

引入依赖（发布到私有 Maven 仓库后，组件自身会把需要的开源依赖一起带进来）：

```xml
<dependency>
    <groupId>org.astec</groupId>
    <artifactId>word-pdf-generator</artifactId>
    <version>1.0.0</version>
</dependency>
```

> 本地想先跑起来：项目根目录执行 `mvn clean test`，产物生成在 `target/test-output/`；手动示例见文末 [第 9 节](#9-命令行示例入口)。

### 性能与预热

首次转换包含 JVM 类加载、系统字体扫描和 FOP 初始化，约 10～13 秒；同一 JVM 内后续每份约 1.5～2 秒。**慢的是一次性初始化，不是 `new` 对象**——所以 Web 服务要在启动阶段预热一次，让第一单也快：

```java
// 通用预热（约 5.7 秒）
WordToPdfGenerator.warmUp();

// 已知常用模板时用真实模板预热更彻底（约 11 秒，含其字体、图片、表格结构），推荐
WordToPdfGenerator.warmUp(Paths.get("templates/bill.docx"));
```

Spring Boot 里放在启动 runner 中：

```java
@Component
public class PdfWarmUp implements ApplicationRunner {
    @Override
    public void run(ApplicationArguments args) throws Exception {
        WordToPdfGenerator.warmUp(Paths.get("templates/bill.docx"));
    }
}
```

默认使用更快的非 XSL 转换路径，NCD 提单实测与原 XSL 路径逐像素一致。若遇到特殊模板排版差异，可切回兼容模式：

```java
new WordToPdfGenerator(new Docx4jPdfConverter().setXslCompatibleMode(true));
```

---

## 功能用法示例

### 1. 占位符替换 + 表格行自动展开

模板里写 `${字段名}`，明细表格写 `${goods.xxx}`（只需留一行样例）：

```
提单号：${blNo}
发货人：${shipper}

| 品名 | 毛重 |
|------|------|
| ${goods.description} | ${goods.grossWeight} |
```

`goods` 传一个 `List`，组件会把样例行复制成 N 行、逐行填值，转 PDF 时自动跨页不截断：

```java
Map<String, Object> data = new HashMap<>();
data.put("blNo", "BL-2026-001234");
data.put("shipper", "深圳某某贸易有限公司");

List<Map<String, Object>> goods = new ArrayList<>();
Map<String, Object> row = new HashMap<>();
row.put("description", "电子元件 MODEL X-1");
row.put("grossWeight", "12,500 KGS");
goods.add(row);
data.put("goods", goods);

new WordToPdfGenerator().generate(
        Paths.get("templates/bill-of-lading.docx"),   // 模板
        Paths.get("output/BL-2026-001234.pdf"),       // 输出
        data);
```

- 占位符被 Word 拆到多个 Run 也能替换；key 大小写不一致会忽略大小写回退并打 WARN
- 点号支持嵌套对象：`${shipper.name}` 取 `data.get("shipper")` 里的 `name`
- 填充值里的 `\n` 会变成真正的换行：
  ```java
  data.put("shipper", "深圳某某有限公司\nNo.88 Kejidao, Shenzhen");
  ```

表头跨页重复（可选）：

```java
XWPFTable table = doc.getTables().get(0);
TableRowExpander.repeatHeaderRow(table, 0);   // 第 0 行作为每页重复表头
```

模板末尾的空段落可能导致多出一页空白——组件已默认清理，如需关闭：

```java
new WordToPdfGenerator().setTrimTrailingEmptyParagraphs(false);   // 默认 true
```

### 2. 数据源：Map / JSON / Java Bean

三种传法效果一样，按手头的数据形态选：

```java
// 1) Map
new WordToPdfGenerator().generate(tpl, pdf, map);

// 2) JSON 字符串（接口/MQ 拿到的原文，直接传）
String json = "{\"blNo\":\"BL-2026-001234\",\"goods\":[{\"description\":\"元件 X-1\"}]}";
new WordToPdfGenerator().generate(tpl, pdf, json);

// 3) JSON 对象（Jackson ObjectNode / fastjson JSONObject）/ Java Bean
new WordToPdfGenerator().generate(tpl, pdf, jsonObject);
new WordToPdfGenerator().generate(tpl, pdf, bean);
```

读 JSON 文件、校验、反向序列化：

```java
Map<String, Object> data = JsonData.parseFile(Paths.get("data.json"));  // UTF-8，自动去 BOM
Map<String, Object> data2 = JsonData.parse(json);                        // 报错带行号列号
String out = JsonData.toJson(data);                                      // Map → JSON
```

类型映射：整数→`Integer`/`Long`，小数→`BigDecimal`（保留原始小数位），字符串原样，布尔→`true`/`false`，`null`→空串，对象→`LinkedHashMap`（配 `${a.b}`），数组→`ArrayList`（配 `${goods.field}` 展开表格行）。

> 内置零依赖 JSON 解析器，不用额外引 Jackson。顶层必须是对象 `{...}`；表格行展开要求数组元素是对象 `[{"desc":"A"},...]`。

### 3. 只填充出 Word / 流式输出（Web 接口）

```java
// 只填充、不转 PDF（想先肉眼检查占位符有没有替换对）
new WordToPdfGenerator().generateDocx(tpl, Paths.get("out/filled.docx"), data);

// 走流：Web 接口直接把 PDF 字节返回，不落盘
ByteArrayOutputStream bos = new ByteArrayOutputStream();
new WordToPdfGenerator().generate(
        Files.newInputStream(tpl), bos, data);   // 第三参同样支持 Map / JSON 字符串 / 对象
byte[] pdfBytes = bos.toByteArray();
```

### 4. PDF 合并

```java
// 同一模板 + 多份数据（批量提单）
new WordToPdfGenerator().generateAndMerge(template, Arrays.asList(data1, data2, data3),
        Paths.get("output/all-bills.pdf"));

// 多个不同模板 + 各自数据
new WordToPdfGenerator().generateAndMerge(Arrays.asList(tplA, tplB, tplC),
        Arrays.asList(dataA, dataB, dataC), Paths.get("output/merged.pdf"));

// 数据是 JSON 字符串时
new WordToPdfGenerator().generateAndMergeJson(template, Arrays.asList(json1, json2), out);

// 只合并已有 PDF（不走模板）
PdfMerger.merge(Arrays.asList(p1, p2, p3), Paths.get("output/all.pdf"));
byte[] merged = PdfMerger.mergeStreams(Arrays.asList(in1, in2));   // Web 接口直接返回
```

列表顺序就是合并后的页序；模板数量与数据数量必须一致。

### 5. 字体配置（业务自带字体）

默认会自动扫描系统字体并映射常见中文字体。若要保证任何机器上排版一致，把字体文件放进业务项目并注册：

```java
new WordToPdfGenerator(new Docx4jPdfConverter()
        .setFontFile("宋体", Paths.get("fonts/simsun.ttc"))        // 本地字体文件
        .setFontResource("黑体", "/fonts/simhei.ttf")             // classpath 下字体
        .setFontMapping("Calibri", "Microsoft YaHei"))            // 模板字体名 → 物理字体名
        .generate(tpl, pdf, data);
```

字体只需在**生成时**可见，不需要嵌入 PDF、查看端也无需安装对应字体（转 PDF 时字形已固化）。

### 6. 水印

```java
new WordToPdfGenerator()
    // 文字水印：浅灰、平铺
    .setWatermark(PdfWatermark.text("内部资料 禁止外传").setFontSize(46).setAlpha(0.10f))
    .generate(template, pdf, data);

// 图片水印
PdfWatermark.image(Paths.get("logo.png")).setImageScale(0.4f).setAlpha(0.06f);
```

三种摆放方式：

```java
// ① 平铺满页（默认），可调间隔：倍数（改字号间距自动跟着变）或 pt 绝对值（固定物理间距）
PdfWatermark.text("CONFIDENTIAL").setGapRatio(2.5f, 3.5f);   // 横向留白=字号×2.5，行距=字号×3.5
PdfWatermark.text("CONFIDENTIAL").setGapPt(120f, 60f);        // 横/纵步长固定 120/60 pt，覆盖倍数

// ② 只在页面正中放一个（不平铺）
PdfWatermark.text("内部资料").setTiled(false);

// ③ 定点：在指定坐标各放一个（百分比 0~1，原点左下角），设了坐标就忽略平铺
PdfWatermark.text("副本").at(0.5f, 0.5f)      // 正中
                     .at(0.85f, 0.08f);       // 右下角
```

显示方向用 `setRotation(角度)`，逆时针为正；也可用内置常量 `HORIZONTAL`(0) / `VERTICAL`(90) /
`DIAGONAL_UP`(45，文字默认) / `DIAGONAL_DOWN`(-45)。图片水印和文字水印都支持上述定位、间隔与方向。

### 7. 图片印章

印章图片用**透明底 PNG**（JPG 会把白底一起盖上去）。

生成时叠加（水印和章可同时用，章在最上层）：

```java
new WordToPdfGenerator()
    .setWatermark(PdfWatermark.text("内部资料").setFontSize(46).setAlpha(0.10f))
    .addSeal(PdfSeal.of(Paths.get("seal.png"))
            .anchorByText("Place and Date of Issue:")   // 哪一页出现这行字就盖哪页
            .setWidth(120))
    .generate(template, pdf, data);
```

盖到模板里 `${seal}` 的位置（最省心，不怕关键词重复、不用调坐标）：

```java
// 模板里写：承运人签章：${seal}
new WordToPdfGenerator()
        .addSeal(PdfSeal.of(Paths.get("seal.png")).anchorByPlaceholder("seal").setWidth(110))
        .generate(template, pdf, data);
```

#### 占位符盖章的定位规则（盖章位置不准先看这里）

`anchorByPlaceholder` 只用于**生成链路**（`generate` / `generateAndMerge`）；对已有 PDF 补章请用 `anchorByText` / `anchorAt`。它的定位和填值行为如下：

1. **值照常填充**：`${seal}` 在数据里有值时，值会正常显示，不会被印章标记吃掉。不在数据里给这个值也没关系（默认填空，避免校验告警）。
2. **隐形边界标记**：组件在值的前后各插入一个 1pt 白字标记（`##SEAL...##`），肉眼看不见，PDF 文本层能抽到，所以定位稳定。代价是复制 PDF 文本时会带出这一小段字符；对文本洁净度有要求就改用 `anchorByText` / `anchorAt`。
3. **默认左边缘对齐**：占位符锚定默认 `LEFT_EDGE`——**章的可见内容左边缘贴住 `${seal}` 的起点**，纵向按填充值区域中心对齐。占位符在同一行文字中间也能盖对位置，不必独占整段。
4. **自动忽略透明留白**：章的位置按 PNG **真正有内容的像素**算，不按整张图框。所以图片四周自带透明边距也不会让章看起来偏移。
5. **值换行也只认起点**：填充值太长折成多行时，只按占位符起点定位，不受后续行影响（不会出现章往左偏一截）。
6. **微调**：想换成中心/右/左/上/下对齐，调 `setPlacement(...)`；位置还差一点用 `.setOffset(dx, dy)`（单位 pt，x 右正、y 上正）。

> 章盖歪的排查顺序：先确认用的是 `anchorByPlaceholder` 还是 `anchorByText`（两者默认对齐不同）→ 用 `ConversionDemo locate <模板> <关键词>` 打出命中位置 → 用 `setPlacement` / `setOccurrence` / `setOffset` 调。

定位方式一览：

| 方式 | 写法 | 适用 |
|------|------|------|
| 占位符（最省心） | `.anchorByPlaceholder("seal")` | 模板里写 `${seal}` 标位置 |
| 关键词 | `.anchorByText("Place and Date of Issue:")` | 对已有 PDF 补章，或模板文字就是盖章处 |
| 关键词第 N 次 | `.anchorByText("签发人").setOccurrence(-1)` | 同一句出现多次时选具体那处（`-1`=最后一处） |
| 百分比坐标 | `.anchorAt(0.75f, 0.15f)` | 版式固定/扫描件（抽不到文字） |
| 指定页码 | `.setPages(1, 3)` | 与上面组合，限定页 |

锚定后还能微调：`.setOffset(10, -6)`、`.setAlpha(0.85f)`、`.setRotation(-15f)`。

对齐方式用 `.setPlacement(...)`：

| 对齐 | 效果 | 默认用于 |
|------|------|----------|
| `COVER` | 章中心与锚点中心重合 | 关键词锚定 `anchorByText` |
| `LEFT_EDGE` | 章可见内容左边缘贴锚点左边缘，纵向居中 | 占位符锚定 `anchorByPlaceholder` |
| `RIGHT` / `LEFT` / `ABOVE` / `BELOW` | 放在锚点四周，不遮挡文字 | — |

> 两种锚定默认对齐不同：关键词锚定默认 `COVER`（中心对齐），占位符锚定默认 `LEFT_EDGE`（左边缘对齐）。切换锚定方式后若位置不对，先检查是不是被另一种的默认值影响了。

真实提单模板的完整写法（填充 + 盖章 + 骑缝章）：

```java
PdfSeal seal = PdfSeal.of(Paths.get("templates/图片1.png"))
        .anchorByPlaceholder("Place Date of Issue")   // 模板里该处写 ${Place Date of Issue}
        .setWidth(110);                                // 不要 setPlacement(RIGHT)，否则章会跑到值右侧
new WordToPdfGenerator()
        .addSeal(seal)
        .generate(template, pdf, data);

// 骑缝章另走 PdfStamper（签名前完成）
PdfStamper.stamp(pdf, pdf, null,
        PdfSeal.of(Paths.get("templates/图片1.png")).setWidth(140).perforation());
```

对已有 PDF 补章/补水印：

```java
PdfStamper.stamp(Paths.get("in.pdf"), Paths.get("out.pdf"),
        PdfWatermark.image(Paths.get("logo.png")).setAlpha(0.06f),
        PdfSeal.of(Paths.get("seal.png")).anchorByText("签发人"));

PdfStamper.stamp(pdf, pdf, watermark, seal);   // 原地叠加（内部先写临时文件再替换）
```

骑缝章（按页切片，每页右侧露一片；**只有图片章有骑缝，数字签名没有**）：

```java
PdfStamper.stamp(pdf, out, null,
        PdfSeal.of(Paths.get("seal.png")).setWidth(140).perforation());
```

> 扫描件 PDF 文字在图片里抽不到，关键词和占位符锚定都失效，只能用 `anchorAt` 按坐标盖。

### 8. 数字签名（PKI）

> **图片章 ≠ 数字签名**：`PdfSeal` 只是画一张 PNG，无防篡改、无身份；`PdfDigitalSignature` 对整份文件算摘要并用私钥签名，改 1 个字节验签就失败，且绑定证书主体。两者可叠加，**顺序必须先章后签**。

三种落地方案按"你的证书/平台在哪"选：

| 方案 | 适用场景 | 对应小节 |
|------|----------|----------|
| **A 传内容返 CMS** | 第三方平台只收待签内容、返回 CMS 签名值，私钥不出平台 | [8.3](#83-方案-a传内容返-cms) |
| **B 传 PDF 返 PDF** | 平台只接受整份上传、签好下载 | [8.4](#84-方案-b传-pdf-返-pdf) |
| **C 自签名** | 自有证书直接签，或现场生成自签证书联调 | [8.1](#81-方案-c自有证书与现场自签) |

#### 8.1 方案 C：自有证书与现场自签

```java
// 用自己的 .p12/.pfx 证书，生成时一并签（组件内部：填充→转PDF→水印→章→签名）
new WordToPdfGenerator()
        .setWatermark(PdfWatermark.text("内部资料").setAlpha(0.08f))
        .addSeal(PdfSeal.of(Paths.get("seal.png")).anchorByPlaceholder("seal"))
        .setDigitalSignature(PdfDigitalSignature
                .ofPkcs12(Paths.get("signer.p12"), "changeit".toCharArray())
                .setName("张三").setReason("承运人确认").setLocation("Chongqing"))
        .generate(template, pdf, data);

// 对已有 PDF 单独签（in == out 也可以，内部走临时文件）
PdfDigitalSignature.ofPkcs12(p12, pwd).setReason("补签").sign(inPdf, outPdf);

// 没有证书时现场生成自签证书（仅联调，不能对外）
PdfDigitalSignature.ofSelfSigned("张三").setReason("本地联调").sign(inPdf, outPdf);

// 一次性生成一张自签 .p12 复用
PdfSelfSignedCertificate.writePkcs12(Paths.get("dev-signer.p12"),
        PdfSelfSignedCertificate.DEFAULT_PASSWORD, "张三");
```

> 自签证书也能盖图片章：`ofSelfSigned(...)` 与 `ofPkcs12(...)` 返回同一个类，可见签名的 API 全都支持，见 8.2。

#### 8.2 可见签名：章和签名一次做完

给 `setVisibleImage(...)` 一张章图，它就成了签名域的外观——阅读器里能看见章，点开签名面板又能看到证书信息，两者受同一份签名保护：

```java
PdfDigitalSignature.ofPkcs12(p12, pwd)
        .setVisibleImage(Paths.get("seal.png"))
        .anchorByText("Signed as Transport Operator:")   // 落在关键词右侧
        .setAnchorPlacement(PdfSeal.Placement.RIGHT)
        .setSize(110, 110)
        .sign(inPdf, outPdf);

// 自签 + 图片章，写法完全一样
PdfDigitalSignature.ofSelfSigned("自签盖章人")
        .setVisibleImage(Paths.get("seal.png"))
        .anchorByText("Signed as Transport Operator:")
        .setSize(110, 110)
        .sign(inPdf, outPdf);
```

定位方式与 `PdfSeal` 一致：`anchorByText` / `setPage(n)`（**0 基**）/ `setRectangle(x, y, w, h)`（左下原点，pt），都不给就落最后一页右下角。

#### 8.3 方案 A：传内容返 CMS

平台接口是"给它待签内容、返回 CMS/PKCS#7 签名值"时走这条。PDF 结构由组件负责，私钥始终在平台侧：

```java
PdfDigitalSignature.ofContentCms((content, digestAlgorithm) -> {
    // content: 待签字节；digestAlgorithm: 建议的摘要算法 "SHA-256" / "SM3"
    return vendorClient.sign(content, digestAlgorithm);   // 换成你的 HTTP/SDK 调用，返回 CMS(DER)
})
.setDigestAlgorithm("SHA-256")
.setName("某某物流有限公司").setReason("承运人确认")
.sign(inPdf, outPdf);
```

平台只收摘要时，在回调里自己算：`MessageDigest.getInstance("SHA256").digest(content)` 再发给平台。返回的必须是 detached CMS SignedData（base64 先 `Base64.getDecoder().decode(...)`）。

#### 8.4 方案 B：传 PDF 返 PDF

平台只接受"整份上传、签好下载"时走这条。`PdfRemoteSigner` 负责投递、质检、落盘：

```java
PdfRemoteSigner.Result result = PdfRemoteSigner.sign(inPdf, outPdf, pdfBytes ->
        vendorClient.uploadAndSign(pdfBytes));   // 返回签好的完整 PDF 字节

System.out.println(result.getVerdict());                // 有效（证书不受本机信任）
System.out.println(result.getLatest().getSignerName()); // 平台证书 CN

// Web 接口不落盘
byte[] signed = PdfRemoteSigner.sign(uploadBytes, pdf -> vendorClient.uploadAndSign(pdf)).getPdf();
```

组件做四道质检（不是 PDF / 没签名 / 验签失败 / 原样退回），任一不过就抛 `IOException` 且不写文件。平台确实只做视觉盖章时传 `false` 放宽：

```java
PdfRemoteSigner.sign(inPdf, outPdf, pdf -> vendorClient.stampOnly(pdf), false);
```

#### 8.5 预留签名域（配合第三方平台 / 手工签）

不少平台要求"PDF 里已经有签名域"，它按域名或矩形把章放进去：

```java
// 按关键词：落在 "Signed as Transport Operator:" 右侧，110x110
PdfSignatureField.createByText(cleanPdf, forPlatform, "Signed as Transport Operator:",
        PdfSeal.Placement.RIGHT, 110, 110, "ShipperSeal");

// 按坐标：第 2 页（0 基）左下角 (330,120)
PdfSignatureField.create(cleanPdf, forPlatform, 1, 330, 120, 120, 120, "ShipperSeal");

PdfSignatureField.list(forPlatform);   // 核对域名、页码、矩形、是否已签
```

适合平台代签、Acrobat/福昕手工签、多主体会签。留域会全量重写 PDF，只能用于未签名文件。

#### 8.6 验签

```java
List<PdfSignatureVerifier.SignatureInfo> list = PdfSignatureVerifier.verify(pdf);
for (PdfSignatureVerifier.SignatureInfo info : list) {
    System.out.println(info);   // 签署人 / 证书主体 / 摘要算法 / 是否覆盖全文
}

// 单项判断
PdfSignatureVerifier.SignatureInfo info = PdfSignatureVerifier.verify(pdf, 0);
info.isIntegrityValid();   // 内容有没有被改（改 1 个字节就 false）
info.isTrusted();          // 证书链能否链到本机信任库（自签证书为 false，不代表签名无效）
info.isCoversWholeFile();  // ByteRange 是否覆盖全文
```

常见结论"有效（证书不受本机信任）"是正常的：内容没被动过，只是这张证书不在你的信任库里。对外签署要用 CA 证书（自签证书只能测试）。

> **签名必须最后一步**：签完再改任何字节（加水印、盖章、合并、转存）都会让签名失效；`PdfStamper` 检测到已签名 PDF 会直接报错。`generateAndMerge` 会先逐份生成、合并，最后对结果签一次。

---

## 开源协议

本项目采用 [Apache License 2.0](LICENSE) 发布。

简单说：

- **可以商用**：闭源系统里直接依赖，不需要开放你的业务代码
- **可以修改、再发布**：保留版权声明和协议文本即可
- **含专利授权**：贡献者不会反过来用专利起诉你
- **不提供担保**：软件按"现状"提供，出问题由使用者自行承担

再发布时请一并保留 [`LICENSE`](LICENSE) 与 [`NOTICE`](NOTICE) 两个文件，并在你的衍生作品中说明做过哪些修改。

第三方依赖各自的协议（均为 Apache 2.0 / MIT / EPL 等宽松协议，可商用）见 [`NOTICE`](NOTICE)。

Copyright 2026 The word-pdf-generator Authors.
