package com.laborlaw.ragkbdemo.agent.verify;

import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule;
import com.laborlaw.ragkbdemo.agent.tool.CalculationRules;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;

import java.util.List;
import java.util.regex.Pattern;

/** The cited provision supplies the period. Only AnswerAssembler inserts the calculated date. */
public final class DeadlineAnswer {
    private static final Pattern ARBITRATION = Pattern.compile("仲裁的?时效(?:期间)?为[一1]年(?:[。，；,;.]|$)");
    private static final Pattern EMPLOYER = Pattern.compile("单位[^。；]{0,100}起(?:三十|30)日内");
    private static final Pattern INDIVIDUAL = Pattern.compile("(?:工伤职工|近亲属|工会组织)[^。；]{0,100}起[一1]年内");

    private DeadlineAnswer() { }

    public static StructuredLegalAnswer candidate(Rule rule, EvidenceContext evidence) {
        for (EvidenceContext.Block block : evidence.blocks()) {
            if (!supports(rule, block.hit())) continue;
            CalculationRules rules = CalculationRules.forRule(rule);
            String summary = rules.applicability() + rules.formula();
            var claim = new StructuredLegalAnswer.Claim(1, StructuredLegalAnswer.ClaimType.CONCLUSION,
                    summary, List.of(block.hit()));
            return new StructuredLegalAnswer(summary, List.of(claim), List.of(), List.of(),
                    List.of(rules.notice()), StructuredLegalAnswer.FIXED_DISCLAIMER);
        }
        return null;
    }

    private static boolean supports(Rule rule, RagRetrievalHit hit) {
        if (hit.sourceTitle() == null || hit.articleNo() == null || hit.quote() == null) return false;
        String quote = hit.quote().replaceAll("(?U)\\s+", "");
        return switch (rule) {
            case LABOR_ARBITRATION_ONE_YEAR -> hit.sourceTitle().matches("(?:中华人民共和国)?劳动争议调解仲裁法")
                    && hit.articleNo().matches("第(?:二十七|27)条") && ARBITRATION.matcher(quote).find();
            case INJURY_EMPLOYER_30_DAYS, INJURY_INDIVIDUAL_ONE_YEAR -> hit.sourceTitle().equals("工伤保险条例")
                    && hit.articleNo().matches("第(?:十七|17)条") && quote.contains("工伤认定")
                    && (rule == Rule.INJURY_EMPLOYER_30_DAYS ? EMPLOYER : INDIVIDUAL).matcher(quote).find();
            default -> false;
        };
    }
}
