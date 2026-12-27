package com.laborlaw.ragkbdemo.agent.verify;

import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic direct-support guard against citation fabrication, cross-item mis-citation,
 * effective-date-only matches, delegation/principle clauses, and unsupported region/year/numeric claims.
 */
@Component
public class DirectSupportCheck {
    private static final Pattern YEAR_PATTERN = Pattern.compile("(?:19|20)\\d{2}");
    private static final Pattern EFFECTIVE_DATE_QUESTION = Pattern.compile("施行|实施|生效|何时|什么时候|哪天生效|哪年实施");
    private static final Pattern QUANTITATIVE_STANDARD_QUESTION = Pattern.compile(
            "最低工资|标准|基数|上限|下限|多少|几倍|几天|几个月|金额|数额|比例|费率|税率|补贴|工资标准|赔偿金多少|补偿金多少");
    private static final Pattern REGION_SUFFIX_PATTERN = Pattern.compile("([\\u4e00-\\u9fa5]{2,5}?)(?:省|市|自治区|特别行政区)");
    private static final Pattern EFFECTIVE_CLAUSE_PATTERN = Pattern.compile(
            "(?:本(?:法|条例|规定|办法|通知|解释|意见|决定))?自?\\s*(?:19|20)\\d{2}\\s*年(?:\\s*\\d{1,2}\\s*月(?:\\s*\\d{1,2}\\s*日)?)?\\s*(?:起)?(?:施行|实施|生效|公布|发布|印发|废止)|"
                    + "公布之?日起?(?:施行|实施|生效)|"
                    + "(?:19|20)\\d{2}\\s*年\\s*\\d{1,2}\\s*月\\s*\\d{1,2}\\s*日\\s*(?:起)?(?:施行|实施|生效|公布|发布|印发|修订|修正|废止)?");
    private static final Pattern ARTICLE_REF_PATTERN = Pattern.compile("第[一二三四五六七八九十百千万零〇\\d]+[条章节款项]");
    private static final Pattern NUMERIC_STANDARD_PATTERN = Pattern.compile(
            "\\d+(?:,\\d{3})*(?:\\.\\d+)?\\s*(?:元|块|%|％|倍|日|天|个月|小时|周)");
    private static final Pattern DELEGATION_OR_PRINCIPLE_PATTERN = Pattern.compile(
            "由省[、，]自治区[、，]直辖市人民政府(?:规定|制定)|"
                    + "具体(?:标准|办法|规定|细则|实施办法)由.{0,20}(?:规定|制定|另行制定|发布)|"
                    + "报国务院备案|另行制定|另行规定|"
                    + "国家实行.{0,12}(?:制度|政策)|"
                    + "遵循合法[、，]公平");
    private static final Pattern ENACTMENT_BOILERPLATE_PATTERN = Pattern.compile(
            "[\\s\\p{P}\\p{Z}]|(?:本(?:法|条例|规定|办法|通知|决定)|公布|发布|印发|修订|修正|废止|施行|实施|生效|通过|会议|人大|常务委员会|之日起|起|自|于)");

    private static final Set<String> NON_REGION_WORDS = Set.of(
            "本市", "该市", "全市", "各市", "城市", "外市", "跨市", "本省", "各省", "该省", "全省",
            "外省", "跨省", "直辖市", "地级市", "县级市", "省市", "市级", "省级", "省内", "市内",
            "某市", "某省", "上市", "入市", "市场", "自治区", "特别行政区", "自治州"
    );

    private static final Set<String> KNOWN_REGIONS = Set.of(
            "北京", "上海", "天津", "重庆",
            "杭州", "深圳", "广州", "南京", "苏州", "武汉", "成都", "西安", "郑州", "长沙",
            "青岛", "大连", "厦门", "宁波", "无锡", "合肥", "福州", "济南", "沈阳", "哈尔滨",
            "长春", "昆明", "贵阳", "南宁", "海口", "兰州", "银川", "西宁", "乌鲁木齐", "呼和浩特",
            "拉萨", "石家庄", "太原", "南昌", "珠海", "佛山", "东莞", "温州",
            "浙江", "广东", "江苏", "山东", "河南", "四川", "湖北", "湖南", "河北", "安徽",
            "福建", "陕西", "山西", "江西", "辽宁", "吉林", "黑龙江", "云南", "贵州", "广西",
            "海南", "甘肃", "宁夏", "青海", "新疆", "内蒙古", "西藏"
    );

    private static final String LEADING_PREFIX_STRIP = "关于询问请问查询在是于去到为的年和与或及";

    public Result check(String question, StructuredLegalAnswer candidate, EvidenceContext evidence) {
        return check(question, candidate, evidence, false);
    }

    public Result check(String question, StructuredLegalAnswer candidate, EvidenceContext evidence,
                        boolean hasCalculatedToolResult) {
        if (candidate == null || evidence == null) {
            return Result.rejected(Reason.NO_GROUNDED_CONCLUSION);
        }
        if ("INSUFFICIENT".equals(candidate.conclusionSummary().strip())) {
            return Result.rejected(Reason.INSUFFICIENT_MARKER);
        }
        Map<EvidenceKey, EvidenceContext.Block> frozen = indexEvidence(evidence);
        if (frozen.isEmpty()) {
            return Result.rejected(Reason.CITATION_NOT_IN_CONTEXT);
        }

        List<StructuredLegalAnswer.Claim> conclusionClaims = new ArrayList<>();
        Set<Integer> resolvedCitationNos = new LinkedHashSet<>();

        for (StructuredLegalAnswer.Claim claim : candidate.claims()) {
            if ((claim.claimType() == StructuredLegalAnswer.ClaimType.CONCLUSION
                    || claim.claimType() == StructuredLegalAnswer.ClaimType.LEGAL_BASIS)
                    && claim.citations().isEmpty()) {
                return Result.rejected(Reason.NO_GROUNDED_CONCLUSION);
            }
            for (RagRetrievalHit hit : claim.citations()) {
                EvidenceContext.Block block = resolveBlock(hit, frozen);
                if (block == null) {
                    return Result.rejected(Reason.CITATION_NOT_IN_CONTEXT);
                }
                resolvedCitationNos.add(block.citationNo());
            }
            if (claim.claimType() == StructuredLegalAnswer.ClaimType.CONCLUSION) {
                conclusionClaims.add(claim);
            }
        }

        if (conclusionClaims.isEmpty()) {
            return Result.rejected(Reason.NO_GROUNDED_CONCLUSION);
        }

        // Collect trusted blocks actually referenced by CONCLUSION claims.
        List<EvidenceContext.Block> conclusionBlocks = new ArrayList<>();
        Set<Integer> conclusionBlockNos = new LinkedHashSet<>();
        for (StructuredLegalAnswer.Claim claim : conclusionClaims) {
            for (RagRetrievalHit hit : claim.citations()) {
                EvidenceContext.Block block = resolveBlock(hit, frozen);
                if (block != null && conclusionBlockNos.add(block.citationNo())) {
                    conclusionBlocks.add(block);
                }
            }
        }

        String safeQuestion = question == null ? "" : question;
        boolean asksEffectiveDate = EFFECTIVE_DATE_QUESTION.matcher(safeQuestion).find();
        boolean asksQuantitative = QUANTITATIVE_STANDARD_QUESTION.matcher(safeQuestion).find();

        List<EvidenceContext.Block> substantiveBlocks = new ArrayList<>();
        boolean sawBlankQuote = false;
        boolean sawEffectiveOnly = false;
        boolean sawDelegationOnly = false;

        for (EvidenceContext.Block block : conclusionBlocks) {
            String quote = block.hit().quote();
            if (quote == null || quote.isBlank()) {
                sawBlankQuote = true;
                continue;
            }
            if (!asksEffectiveDate && isEffectiveDateOnly(quote)) {
                sawEffectiveOnly = true;
                continue;
            }
            if (!hasCalculatedToolResult && asksQuantitative && isDelegationOrPrincipleOnly(quote)) {
                sawDelegationOnly = true;
                continue;
            }
            substantiveBlocks.add(block);
        }

        if (substantiveBlocks.isEmpty()) {
            if (sawEffectiveOnly) return Result.rejected(Reason.EFFECTIVE_DATE_ONLY);
            if (sawDelegationOnly) return Result.rejected(Reason.DELEGATION_OR_PRINCIPLE_ONLY);
            if (sawBlankQuote) return Result.rejected(Reason.EMPTY_QUOTE);
            return Result.rejected(Reason.NO_GROUNDED_CONCLUSION);
        }

        if (!hasCalculatedToolResult) {
            Set<String> requiredRegions = extractRegions(safeQuestion);
            if (!requiredRegions.isEmpty() && !allRegionsSupported(requiredRegions, substantiveBlocks)) {
                return Result.rejected(Reason.REGION_NOT_SUPPORTED);
            }

            Set<String> requiredYears = extractYears(safeQuestion);
            if (!requiredYears.isEmpty() && (asksQuantitative || !requiredRegions.isEmpty())) {
                if (!allYearsSupported(requiredYears, substantiveBlocks)) {
                    return Result.rejected(Reason.YEAR_NOT_SUPPORTED);
                }
            }

            if (asksQuantitative && !hasNumericStandard(substantiveBlocks)) {
                return Result.rejected(Reason.MISSING_NUMERIC_STANDARD);
            }
        }

        return new Result(true, Reason.SUPPORTED, List.copyOf(resolvedCitationNos));
    }

    private Map<EvidenceKey, EvidenceContext.Block> indexEvidence(EvidenceContext evidence) {
        Map<EvidenceKey, EvidenceContext.Block> index = new LinkedHashMap<>();
        for (EvidenceContext.Block block : evidence.blocks()) {
            EvidenceKey key = EvidenceKey.of(block.hit());
            if (key != null) {
                index.putIfAbsent(key, block);
            }
        }
        return index;
    }

    private EvidenceContext.Block resolveBlock(RagRetrievalHit hit, Map<EvidenceKey, EvidenceContext.Block> frozen) {
        EvidenceKey key = EvidenceKey.of(hit);
        return key == null ? null : frozen.get(key);
    }

    private boolean isEffectiveDateOnly(String quote) {
        String withoutDates = EFFECTIVE_CLAUSE_PATTERN.matcher(quote).replaceAll("");
        String withoutArticles = ARTICLE_REF_PATTERN.matcher(withoutDates).replaceAll("");
        String remaining = ENACTMENT_BOILERPLATE_PATTERN.matcher(withoutArticles).replaceAll("");
        return remaining.isEmpty();
    }

    private boolean isDelegationOrPrincipleOnly(String quote) {
        return DELEGATION_OR_PRINCIPLE_PATTERN.matcher(quote).find()
                && !containsSubstantiveNumericValue(quote);
    }

    private boolean hasNumericStandard(List<EvidenceContext.Block> blocks) {
        for (EvidenceContext.Block block : blocks) {
            if (containsSubstantiveNumericValue(block.hit().quote())) {
                return true;
            }
        }
        return false;
    }

    private boolean containsSubstantiveNumericValue(String quote) {
        if (quote == null || quote.isBlank()) return false;
        String stripped = EFFECTIVE_CLAUSE_PATTERN.matcher(quote).replaceAll("");
        stripped = ARTICLE_REF_PATTERN.matcher(stripped).replaceAll("");
        return NUMERIC_STANDARD_PATTERN.matcher(stripped).find();
    }

    private Set<String> extractYears(String question) {
        Set<String> years = new LinkedHashSet<>();
        Matcher matcher = YEAR_PATTERN.matcher(question);
        while (matcher.find()) {
            years.add(matcher.group());
        }
        return years;
    }

    private boolean allYearsSupported(Set<String> requiredYears, List<EvidenceContext.Block> blocks) {
        for (String year : requiredYears) {
            boolean matched = false;
            for (EvidenceContext.Block block : blocks) {
                String quote = block.hit().quote();
                if (quote == null) continue;
                String strippedQuote = EFFECTIVE_CLAUSE_PATTERN.matcher(quote).replaceAll("");
                if (strippedQuote.contains(year)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) return false;
        }
        return true;
    }

    private Set<String> extractRegions(String question) {
        Set<String> regions = new LinkedHashSet<>();
        Matcher matcher = REGION_SUFFIX_PATTERN.matcher(question);
        while (matcher.find()) {
            String full = matcher.group();
            String core = stripLeadingNoise(matcher.group(1));
            if (core.length() >= 2 && !NON_REGION_WORDS.contains(full) && !NON_REGION_WORDS.contains(core)) {
                regions.add(core);
            }
        }
        for (String known : KNOWN_REGIONS) {
            if (question.contains(known)) {
                regions.add(known);
            }
        }
        return regions;
    }

    private String stripLeadingNoise(String raw) {
        int start = 0;
        while (start < raw.length() && LEADING_PREFIX_STRIP.indexOf(raw.charAt(start)) >= 0) {
            start++;
        }
        return raw.substring(start);
    }

    private boolean allRegionsSupported(Set<String> requiredRegions, List<EvidenceContext.Block> blocks) {
        for (String region : requiredRegions) {
            boolean matched = false;
            for (EvidenceContext.Block block : blocks) {
                String title = block.hit().sourceTitle() == null ? "" : block.hit().sourceTitle();
                String quote = block.hit().quote() == null ? "" : block.hit().quote();
                if (title.contains(region) || quote.contains(region)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) return false;
        }
        return true;
    }

    public enum Reason {
        SUPPORTED,
        NO_GROUNDED_CONCLUSION,
        CITATION_NOT_IN_CONTEXT,
        EMPTY_QUOTE,
        EFFECTIVE_DATE_ONLY,
        DELEGATION_OR_PRINCIPLE_ONLY,
        REGION_NOT_SUPPORTED,
        YEAR_NOT_SUPPORTED,
        MISSING_NUMERIC_STANDARD,
        INSUFFICIENT_MARKER
    }

    public record Result(boolean supported, Reason reason, List<Integer> citationNos) {
        public Result {
            citationNos = List.copyOf(citationNos == null ? List.of() : citationNos);
        }

        static Result rejected(Reason reason) {
            return new Result(false, reason, List.of());
        }
    }

    private record EvidenceKey(long chunkRefId, long documentVersionId) {
        private static EvidenceKey of(RagRetrievalHit hit) {
            if (hit == null || hit.chunkRefId() == null || hit.documentVersionId() == null
                    || hit.chunkRefId() <= 0 || hit.documentVersionId() <= 0) {
                return null;
            }
            return new EvidenceKey(hit.chunkRefId(), hit.documentVersionId());
        }
    }
}
