package com.jerocine.shell.epid;

/**
 * 集名身份键（与 server/internal/danmu/episode_key.go v2、web/src/utils/episodeKey.ts 同规,
 * 2026-11-07；黄金用例与 Go/TS 测试同一组 —— 三端同规, 任一侧改动必须同组通过）。
 *
 * <p>用途（方案-epid §5）: 切源对齐 —— SameEpisode′（日期双有不等→否决）+ 同键按序配对;
 * 期号经他源桥接归一（bridgeNum）。
 *
 * <p>触发口径: epid 只给「综艺/衍生形态」的集（日期/上中下/变体/栏目任一）;
 * 裸「第N集/期/话/回」与 E 圆号形态不触发（剧的常态, 位置兜底即可）。
 */
public final class EpisodeKey {

    /** 空标题的共享实例（避免反复 new） */
    private static final EpisodeKey EMPTY = new EpisodeKey("", 0, 0, "", "", 0, "");

    /** YYYYMMDD（三格式归一后） */
    public final String date;
    /** 第N期/集/话/回/季/部（无则 0） */
    public final int num;
    /** E01/EP01（无则 0） */
    public final int eNum;
    /**
     * **主部分（复合单段）**：上/中/下；若紧跟（最多隔一个左括号）还有 上/中/下 ⇒ 复合为「中上」「中下」「上中」等。
     * P0-1c（2026-11-10）：由 `part` + `sub` 两字段合并为**一个复合字段** —— 少一个字段、少一处三端同步面，
     * 且让 `epid` 串自足（`p=中上`）。比较规则见 {@link #partCompatible}（**前缀相容**）。
     */
    public final String part;
    /** 有意义变体，字典序 `|` 连接 */
    public final String variant;
    /**
     * **变体序号**（无则 0）：变体词后**紧跟**的数字 —— 「特辑2」⇒ (variant=特辑, variantNum=2)。
     * 必须与变体复合为身份：否则「特辑1..5」坍缩成同一 variant，L3a 组内不唯一 ⇒ 整组配不上
     * （桃花坞6 特辑 4~5 集丢弹幕的根因；P0-1a，2026-11-10 三端同规）。纯日期/长数字不取。
     */
    public final int variantNum;
    /** 栏目/系列名（正片为空；连续片段提取，绝不跨段拼字） */
    public final String series;

    private EpisodeKey(String date, int num, int eNum, String part, String variant, int variantNum, String series) {
        this.date = date;
        this.num = num;
        this.eNum = eNum;
        this.part = part;
        this.variant = variant;
        this.variantNum = variantNum;
        this.series = series;
    }

    /** 解析集名（与 Go/TS v2 语义一致） */
    public static EpisodeKey parse(String title) {
        String s = title == null ? "" : title.trim();
        if (s.isEmpty()) return EMPTY;
        // 日期格式归一(先于一切提取): 破折/点分 → 8 位
        s = s.replaceAll("((?:19|20)\\d{2})[-.](\\d{2})[-.](\\d{2})", "$1$2$3");
        s = s.replaceAll("会员|未公开|未播|直拍|完整版|未删减", "");
        String date = "";
        String dateTail = "";
        // P2: 主式带「尾随 1~2 位当日集序」(lookahead 防吃不透明长编号); 不命中再退纯 8 位
        java.util.regex.Matcher dm = java.util.regex.Pattern.compile("(?:19|20)\\d{6}\\d{0,2}(?!\\d)").matcher(s);
        if (dm.find()) {
            date = dm.group().substring(0, 8);
            dateTail = dm.group().substring(8);
        } else {
            java.util.regex.Matcher dm2 = java.util.regex.Pattern.compile("(?:19|20)\\d{6}").matcher(s);
            if (dm2.find()) date = dm2.group();
        }
        int num = 0;
        java.util.regex.Matcher nm = java.util.regex.Pattern.compile("第\\s*(\\d{1,4})\\s*[期集话回季部]").matcher(s);
        if (nm.find()) num = Integer.parseInt(nm.group(1));
        int eNum = 0;
        java.util.regex.Matcher em = java.util.regex.Pattern.compile("(?:^|[^A-Za-z])(?:E|EP)\\s*0*(\\d{1,3})(?:\\D|$)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(s);
        if (em.find()) eNum = Integer.parseInt(em.group(1));
        String part = parsePart(s);
        // P2（2026-11-12 评审）: 日期尾随「当日集序」进 p 段(parsePart 命中 上/中/下 时不叠加 ——
        // 复合值过不了 epk 的 isPartMark 校验); 与 Go dateSeqTail 同规
        if (!dateTail.isEmpty() && part.isEmpty()) part = dateTail;
        String variant = "";
        java.util.regex.Matcher vm = java.util.regex.Pattern.compile("加更|陪看|纯享|先导|超前|彩蛋|特辑|花絮|预告|番外").matcher(s);
        java.util.TreeSet<String> vs = new java.util.TreeSet<>();
        while (vm.find()) vs.add(vm.group());
        // ⚠️ M1（2026-11-11 评审）：变体集合用 `,` 连接而**不是 `|`**（`|` 是 epid/epk 的段分隔符，
        // 多变体会把串写成 7 段 ⇒ 服务端拒收 + web parseEpid 恒 null + 落库坏串 ✗）
        if (!vs.isEmpty()) variant = String.join(",", vs);
        // 变体序号（P0-1a）: 变体词后**紧跟**的数字（最多隔一个左括号/空白）。
        //   特辑2 → 2 ／ 加更版1 → 0（隔着「版」）／ 特辑2026 → 0（避免吞日期）
        //   注: `(?:[^0-9]|$)` 消费一个后继字符做等价断言 —— 与 Go RE2（不支持 lookahead）同写法
        int variantNum = 0;
        java.util.regex.Matcher vnm = java.util.regex.Pattern
                .compile("(?:加更|陪看|纯享|先导|超前|彩蛋|特辑|花絮|预告|番外)[\\s（(【\\[《「『]*(\\d{1,3})(?:[^0-9]|$)")
                .matcher(s);
        if (vnm.find()) variantNum = Integer.parseInt(vnm.group(1));
        return new EpisodeKey(date, num, eNum, part, variant, variantNum, seriesOf(s));
    }

    /**
     * 解析**主部分（复合）**：最先出现的 上/中/下；若紧跟（最多隔一个左括号）还有 ⇒ 拼成复合值「中上」。
     * 次部分只在紧邻时才算，避免把摘要正文当成分支标记。
     */
    /**
     * 2026-12-05: {@code String#codePoints().toArray()} 是 API 24+，minSdk 21 上
     * Android 6 会 NoClassDefFoundError。改用 codePointCount/codePointAt（API 1）手工取码点，
     * 含代理对时逐位等价。
     */
    private static int[] codePointsOf(String s) {
        int count = s.codePointCount(0, s.length());
        int[] cps = new int[count];
        int idx = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            cps[idx++] = cp;
            i += Character.charCount(cp);
        }
        return cps;
    }

    private static String parsePart(String s) {
        int[] cps = codePointsOf(s);
        for (int i = 0; i < cps.length; i++) {
            int c = cps[i];
            if (c == '上' || c == '中' || c == '下') {
                StringBuilder out = new StringBuilder(new String(Character.toChars(c)));
                int j = i + 1;
                if (j < cps.length && isLeftBracket(cps[j])) j++;
                if (j < cps.length && (cps[j] == '上' || cps[j] == '中' || cps[j] == '下')) {
                    out.append(Character.toChars(cps[j]));
                }
                return out.toString();
            }
        }
        return "";
    }

    private static boolean isLeftBracket(int c) {
        return c == '（' || c == '(' || c == '【' || c == '[' || c == '《' || c == '「' || c == '『';
    }

    /**
     * 栏目名 v2: 跨度删除 + 最长纯汉字连续段 —— 连续性由构造保证（用户拍板：绝不跨段拼字）。
     * 删除动作以 \u0000 占位为界；只做两类边界截断：尾部 上/中/下、首个「季」处；要求 2~8 字。
     */
    private static String seriesOf(String s) {
        int ci = s.indexOf('：');
        int ci2 = s.indexOf(':');
        if (ci < 0 || (ci2 >= 0 && ci2 < ci)) ci = ci2 >= 0 ? ci2 : ci;
        if (ci >= 0) s = s.substring(0, ci);
        s = s.replaceAll("【[^】]*】|（[^）]*）|\\([^)]*\\)|《[^》]*》|「[^」]*」|『[^』]*』|\\[[^\\]]*\\]", "\u0000");
        s = s.replaceAll("第\\s*\\d{0,8}\\s*[期集话回季部]", "\u0000");
        s = s.replaceAll("(?:19|20)\\d{6}", "\u0000");
        s = s.replaceAll("第\\s*[\\d一二三四五六七八九十零两]+\\s*季", "\u0000");
        s = s.replaceAll("(?i)(?:^|[^A-Za-z])(?:E|EP)\\s*0*\\d{1,3}(?:\\D|$)", "\u0000");
        s = s.replaceAll("加更|陪看|纯享|先导|超前|彩蛋|特辑|花絮|预告|番外", "\u0000");
        s = s.replaceAll("会员|未公开|未播|直拍|完整版|未删减", "\u0000");
        String best = "";
        for (String frag : s.split("[^\u4e00-\u9fff]+")) {
            if (frag.isEmpty()) continue;
            // 尾部 part 标记截断（上/中/下总在栏目名之后; 全 BMP 单字符, char 操作即可）
            while (!frag.isEmpty()) {
                char last = frag.charAt(frag.length() - 1);
                if (last != '上' && last != '中' && last != '下') break;
                frag = frag.substring(0, frag.length() - 1);
            }
            // 「季」边界截断
            int qi = frag.indexOf('季');
            if (qi >= 0) frag = frag.substring(0, qi);
            int len = frag.length();
            if (len < 2 || len > 8) continue;
            if (frag.equals("正片") || frag.equals("国语") || frag.equals("粤语") || frag.equals("原声")
                    || frag.equals("普通话") || frag.equals("双语")) continue;
            if (len > best.length()) best = frag;
        }
        return best;
    }

    /**
     * 主部分是否指向同一支 —— **前缀相容**（P0-1c 2026-11-10，替代旧「part 严格 + sub 通配」两段式）：
     * 一方为空 ⇒ 通配（App 常只有「中」而库里是「中（上）/（下）」）；短的是长的前缀 ⇒ 相容（`中` ⊂ `中上`）；
     * 互不为前缀 ⇒ 不相容（`中上` ≠ `中下`，**区分仍在**）。与旧实现逐例等价。
     */
    public static boolean partCompatible(EpisodeKey a, EpisodeKey b) {
        return partCompatible(a.part, b.part);
    }

    /**
     * 主部分（串形态）是否相容。P2（2026-11-12）：**数字序位不做前缀相容** —— 前缀规则是为
     * 「中」⊂「中上」设计的，日期尾随集序 "1" 与 "12" 是不同集 ⇒ 任一侧为纯数字时要求严格相等。
     */
    private static boolean partCompatible(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return true;
        if (isDigitSeq(a) || isDigitSeq(b)) return a.equals(b);
        return a.startsWith(b) || b.startsWith(a);
    }

    /** P2: 纯数字串（日期尾随「当日集序」形态）判定。 */
    private static boolean isDigitSeq(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    /** SameEpisode′（日期双有不等 → 否决, 硬证据）；P0-1a: 变体序号纳入身份 */
    public static boolean sameEpisode(EpisodeKey a, EpisodeKey b) {
        if (!a.variant.equals(b.variant) || a.variantNum != b.variantNum || !a.series.equals(b.series))
            return false;
        if (!a.date.isEmpty() && !b.date.isEmpty()) {
            if (!a.date.equals(b.date)) return false;
            return partCompatible(a, b);
        }
        if (a.num > 0 && b.num > 0 && a.num == b.num) return partCompatible(a, b);
        if (a.eNum > 0 && b.eNum > 0 && a.eNum == b.eNum) return true;
        return false;
    }

    /**
     * P0-1c（2026-11-10）：**身份串相容**（对齐 EXACT 档用）。与"epid 串全等"只差一处 —— `p` 段按
     * **前缀相容**比较，其余 `s` / `v`（含变体序号）/ `n` / `d` 四段仍要求**全等**。
     * 逐例等价于合并前的「`epid` 全等 && `sameEpisode`」。
     */
    public static boolean epidCompatible(EpisodeKey a, EpisodeKey b) {
        if (!a.series.equals(b.series) || !a.variant.equals(b.variant) || a.variantNum != b.variantNum) return false;
        if (a.num != b.num || !a.date.equals(b.date)) return false;
        return partCompatible(a, b);
    }

    /**
     * 综艺/衍生形态判定（epid 只给触发的集）。
     *
     * <p>2026-11-11 放宽（与 Go `EpisodeTriggered` / web `episodeTriggered` 同规）：**序号也算触发** ——
     * 「第01集」这类纯序号集名在**片内**是明确唯一的（同剧第 3 集 ↔ 另一个源的第 3 集）⇒ 必须产 `n=3`。
     * 旧设计误加"必须**全局**唯一"的前提 ✗：实际比较都在**片内**（续播同片源内、切源同片两源、
     * 弹幕池键带 `mid:`）⇒ 跨片 `n` 重复不会被比较 ✓
     * 仍不触发：E/EP 圆号（epid 串不含 `e` 段）与无任何信息的裸集名。
     */
    public boolean triggered() {
        return !date.isEmpty() || !part.isEmpty() || !variant.isEmpty() || !series.isEmpty() || num > 0;
    }

    /**
     * P0-3c（2026-11-10）：把 epid 串（`s=..|v=..|p=..|n=..|d=..`，5 段，缺值 `-`）拆成 5 段。
     * 返回顺序 `[s, v, p, n, d]`；空串 / 段数不对 / 含未知键 ⇒ null（当作"无 epid"）。
     * 与 web `parseEpid`、Go 侧同规。
     */
    public static String[] parseEpid(String epid) {
        String raw = epid == null ? "" : epid.trim();
        if (raw.isEmpty()) return null;
        String[] seg = raw.split("\\|", -1);
        if (seg.length != 5) return null;
        String[] out = new String[]{"", "", "", "", ""};
        for (String kv : seg) {
            int i = kv.indexOf('=');
            if (i <= 0) return null;
            String key = kv.substring(0, i);
            String raw3 = kv.substring(i + 1);
            String val = "-".equals(raw3) ? "" : raw3;
            switch (key) {
                case "s": out[0] = val; break;
                case "v": out[1] = val; break;
                case "p": out[2] = val; break;
                case "n": out[3] = val; break;
                case "d": out[4] = val; break;
                default: return null;
            }
        }
        return out;
    }

    /**
     * P0-3c / **方案2 两档身份**（2026-11-10）：在**目标源集名列表**里按 epid 定位集下标；
     * 定位不到返回 -1（调用方回退 {@code episodeIndex} —— 方案 §3.1.9 的两级回退）。与 web 同口径：
     *
     * <ol>
     *   <li>① <b>强等</b>：{@link #epid()} 与存储 epid <b>串全等</b> —— 同源集序变化（重排/插集/补集）也能对上；</li>
     *   <li>② <b>弱等（相容）</b>：{@code s} / {@code v}（含变体序号，连接符为 <b>`,`</b> —— M1）必须<b>相等</b>；
     *       {@code n} / {@code p} / {@code d} 三段<b>单边缺失视为通配、双有须过各自规则</b>
     *       （{@code n}/{@code d} 相等，{@code p} 前缀相容）；且<b>候选唯一</b>才采纳（多个 ⇒ -1，宁缺勿错）。</li>
     * </ol>
     *
     * <p>为什么需要②档：桥接只补 {@code n}，而 {@code p} 是「相容」非「相等」、{@code d} 可能一侧缺失
     * ⇒ 借到期号后<b>串仍可能不等</b> ⇒ 必须由②档兜住。
     * <p>⚠️ <b>不采用「把 d/p 填过来」</b>：它们是<b>原始事实</b>，填了就成编造，且会污染 {@code d} 这条硬证据
     * （"—用日期相等判同集、又把日期填过去当证据"＝循环论证）—— 方案 §4「禁止填事实」。
     */
    /**
     * epid 短码（hash 形态，2026-11-16）—— 与 Go {@code danmu.EpidHash} / web {@code epidHash} **同算法**：
     * FNV-1a 64-bit → base36 小写（无符号；长度 ≤13、字符集 {@code [0-9a-z]}，URL 非保留）。
     *
     * <p>用途：端侧**优先用短码判等/存储**（{@code epid} 原串备用）。**判等语义与 epid 全等完全一致**
     * （hash 是 epid 的纯函数）⇒ 不引入任何新匹配规则。输入按 **UTF-8 字节**哈希（epid 含中文）。
     * ⚠️ 黄金值（三端对齐锚点）：{@code "s=-|v=-|p=-|n=1|d=-" => "2y60kj4pkp7rs"}；改算法必须带版本位。
     */
    public static String epidHash(String epid) {
        byte[] bytes = epid.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        long h = 0xcbf29ce484222325L; // FNV-1a 64 offset basis
        for (byte b : bytes) {
            h ^= (b & 0xffL);
            h *= 0x100000001b3L; // FNV prime 64（long 溢出回绕 = 无符号 64 位乘法）
        }
        return Long.toUnsignedString(h, 36);
    }

    /**
     * 端侧**判等定位**（简化版，2026-11-16）—— 替代两档 {@link #indexByEpid}（后者保留兼容/对照）：
     * 在**目标源的服务端 epid 列表**里做**全等比较**，命中返回下标，否则 -1（调用方回退 {@code episodeIndex}）。
     *
     * <p>为什么可以全等：端侧只写服务端下发值，且每集都带服务端 {@code epid} ⇒ 两边同池同规则 ⇒
     * "同集即同串"（方案 §3）。**不再有**单边通配 / {@code p} 前缀相容（方案 §1 三条边界）。
     * 优先比短码（{@link #epidHash}），原串同时兜底（形态切换期双读）。
     */
    public static int indexByServerEpid(String want, java.util.List<String> epids) {
        if (want == null || want.isEmpty() || epids == null || epids.isEmpty()) {
            return -1;
        }
        String wantHash = epidHash(want);
        for (int i = 0; i < epids.size(); i++) {
            String cand = epids.get(i);
            if (cand == null || cand.isEmpty()) {
                continue;
            }
            if (cand.equals(want) || epidHash(cand).equals(wantHash)) {
                return i;
            }
        }
        return -1;
    }

    public static int indexByEpid(String epid, java.util.List<String> titles) {
        String[] want = parseEpid(epid);
        if (want == null || titles == null || titles.isEmpty()) return -1;
        // L7（2026-11-11 评审）：① 档也用 **trim 后**的串比较（与 `parseEpid` 的入参归一一致）——
        // 否则同一入参在 ① 与 ② 两条路径上行为不一致（② 会 trim、① 不会）✗。
        final String raw = epid.trim();
        for (int i = 0; i < titles.size(); i++) {
            String t = titles.get(i) == null ? "" : titles.get(i);
            if (parse(t).epid().equals(raw)) return i;
        }
        // F6（2026-11-11 评审；**同日放宽，与 Go/web 同规**）：只拒绝"**任何段都空**"的串
        //（s[0]/v[1]/p[2]/n[3]/d[4] 全空 = 裸集名）。序列号型（只有 n）在**片内**明确唯一
        //（连续剧/动漫的「第01集」）⇒ 必须放行；"必须全局唯一"本就是错误前提（比较永在片内）。
        if (want[0].isEmpty() && want[1].isEmpty() && want[2].isEmpty()
                && want[3].isEmpty() && want[4].isEmpty()) return -1;
        int wantN = 0;
        if (!want[3].isEmpty()) {
            try {
                wantN = Integer.parseInt(want[3]);
            } catch (NumberFormatException ignore) {
                wantN = 0;
            }
        }
        int only = -1;
        for (int i = 0; i < titles.size(); i++) {
            EpisodeKey k = parse(titles.get(i) == null ? "" : titles.get(i));
            String kv = (!k.variant.isEmpty() && k.variantNum > 0)
                    ? k.variant + "#" + k.variantNum : k.variant;
            if (!k.series.equals(want[0]) || !kv.equals(want[1])) continue;
            // 期号：双有必须相等（不得整体忽略 —— 否则「第3期」会被「第2期」顶上）；单边缺 ⇒ 通配
            if (wantN > 0 && k.num > 0 && wantN != k.num) continue;
            // 日期：双有必须相等（硬证据）；单边缺 ⇒ 通配
            if (!want[4].isEmpty() && !k.date.isEmpty() && !k.date.equals(want[4])) continue;
            // 主次：双有必须前缀相容（数字序位除外, 见 partCompatible）；单边缺 ⇒ 通配
            if (!want[2].isEmpty() && !k.part.isEmpty() && !partCompatible(k.part, want[2])) continue;
            if (only >= 0) return -1;
            only = i;
        }
        return only;
    }

    /** 5 段身份串: s|v|p|n|d, 缺值填 `-`（`v` 段含变体序号 `v=特辑#2`；触发的集必有） */
    public String epid() {
        String v = variant.isEmpty() ? "-" : (variantNum > 0 ? variant + "#" + variantNum : variant);
        return "s=" + (series.isEmpty() ? "-" : series)
                + "|v=" + v
                + "|p=" + (part.isEmpty() ? "-" : part)
                + "|n=" + (num > 0 ? String.valueOf(num) : "-")
                + "|d=" + (date.isEmpty() ? "-" : date);
    }

    /** 返回期号被替换后的键（桥接归一用）; n<=0 返回原键。 */
    public EpisodeKey withNum(int n) {
        return n <= 0 ? this : new EpisodeKey(date, n, eNum, part, variant, variantNum, series);
    }

    /** 当前集 epid（触发的集必有; 期号缺失经桥接归一写入 n 段）。未触发返回 null（调用方回退位置兜底）。 */
    public static String epidFor(EpisodeKey cur, EpisodeKey[] others) {
        if (!cur.triggered()) return null;
        EpisodeKey k = cur;
        if (k.num == 0 && !k.date.isEmpty()) {
            k = k.withNum(bridgeNum(k, others));
        }
        return k.epid();
    }

    /**
     * 期号桥接（§5.1 归一）: 在其余源的键里找「期号+日期并存、日期相等、栏目/变体一致、part 相容」
     * 的集读其期号; 多个候选期号不一致 → 放弃（宁缺勿错）。返回 0 = 桥接失败。
     */
    public static int bridgeNum(EpisodeKey cur, EpisodeKey[] others) {
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        if (others != null) {
            for (EpisodeKey k : others) {
                if (k == null || k.num == 0 || k.date.isEmpty() || !k.date.equals(cur.date)) continue;
                if (!k.variant.equals(cur.variant) || !k.series.equals(cur.series)) continue;
                if (!partCompatible(cur, k)) continue;
                seen.add(k.num);
            }
        }
        if (seen.size() == 1) {
            for (Integer n : seen) return n;
        }
        return 0;
    }

    // ==================== epk 传输串 / 期号派生（弹幕 M2, 2026-12-25; 与 web utils/episodeKey.ts 同规同签名） ====================

    /**
     * v1 版本化传输串（web {@code EPKEY_VERSION='v1'}; 服务端 {@code ParseEpisodeKey} 消费此格式）。
     * ordinal 当前恒 0（web 实际调用同）; {@code from} = 期号来源 self|bridge|anchor|none（P1-3,
     * 供服务端落库统计, **不参与身份判定**）。
     */
    public static String serializeEpisodeKey(EpisodeKey k, int ordinal, String from) {
        return "v1|d=" + k.date
                + "|n=" + (k.num > 0 ? k.num : 0)
                + "|e=" + (k.eNum > 0 ? k.eNum : 0)
                + "|p=" + k.part
                + "|v=" + k.variant
                + "|vn=" + (k.variantNum > 0 ? k.variantNum : 0)
                + "|s=" + k.series
                + "|o=" + (ordinal > 0 ? ordinal : 0)
                + "|from=" + (from == null || from.isEmpty() ? "none" : from);
    }

    /**
     * 当前集的传输串。**只有触发的集才发**（未触发返回 ""，与 {@link #epidFor} 同口径）——
     * 否则裸集名也会多带一份冗余身份。num&gt;0 覆盖期号（桥接/锚点归一值）。
     */
    public static String epKeyString(String title, int num, int ordinal, String from) {
        EpisodeKey k = parse(title);
        if (!k.triggered()) return "";
        if (num > 0) k = k.withNum(num);
        return serializeEpisodeKey(k, ordinal, from);
    }

    /**
     * 锚点期号（**单源片专用兜底**）—— 期号 = 本片同栏目组「正片『上』」日期集合中**不晚于本集日期**的个数。
     * 口径对齐 web {@code anchorNumFor}：只数同 series 组的「上」（复合 part「上中」也算）、日期去重；
     * 「上」不足 2 个不猜（返回 0）；本集无日期 / 有变体 ⇒ 0。
     */
    public static int anchorNumFor(String title, String[] allTitles) {
        EpisodeKey k = parse(title);
        if (k.date.isEmpty() || !k.variant.isEmpty()) return 0;
        java.util.TreeSet<String> dates = new java.util.TreeSet<>();
        if (allTitles != null) {
            for (String t : allTitles) {
                if (t == null) continue;
                EpisodeKey o = parse(t);
                // ⚠️ 只数**同一栏目组**的「上」：正片组 series=''；衍生栏目各数各的（web 2026-11-09 扩展口径）
                if (!o.series.equals(k.series) || !o.variant.isEmpty()) continue;
                if (!o.part.startsWith("上")) continue;
                if (!o.date.isEmpty()) dates.add(o.date);
            }
        }
        if (dates.size() < 2) return 0;
        int n = 0;
        for (String d : dates) {
            if (d.compareTo(k.date) <= 0) n++;
        }
        return n;
    }

    /** A2 现算期号（传聚合接口 epNum）: 自带期号直接用 → 他源桥接 → **锚点兑底**；都不行返回 0（web derivedNumFor 同规）。 */
    public static int derivedNumFor(String title, String[] allTitles) {
        EpisodeKey k = parse(title);
        if (!k.triggered()) return 0;
        if (k.num > 0) return k.num;
        if (k.date.isEmpty()) return 0;
        int bridged = bridgeNum(k, parseAll(allTitles));
        if (bridged > 0) return bridged;
        return anchorNumFor(title, allTitles);
    }

    /** 期号来源（P1-3）: self|bridge|anchor|none —— 与 {@link #derivedNumFor} **严格同一降级顺序**，只做标注（web derivedNumSourceFor 同规）。 */
    public static String derivedNumSourceFor(String title, String[] allTitles) {
        EpisodeKey k = parse(title);
        if (!k.triggered()) return "none";
        if (k.num > 0) return "self";
        if (k.date.isEmpty()) return "none";
        if (bridgeNum(k, parseAll(allTitles)) > 0) return "bridge";
        if (anchorNumFor(title, allTitles) > 0) return "anchor";
        return "none";
    }

    /** 批量解析（桥接/锚点池）；null/空串产 EMPTY 键，数组内无 null。 */
    private static EpisodeKey[] parseAll(String[] titles) {
        if (titles == null) return new EpisodeKey[0];
        EpisodeKey[] out = new EpisodeKey[titles.length];
        for (int i = 0; i < titles.length; i++) {
            out[i] = titles[i] == null ? EMPTY : parse(titles[i]);
        }
        return out;
    }
}
