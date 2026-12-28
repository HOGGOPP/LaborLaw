package com.laborlaw.ragkbdemo.contract.privacy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest;
import com.laborlaw.ragkbdemo.contract.api.RedactedContractInput;
import com.laborlaw.ragkbdemo.security.QuestionRedactor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest.Scope.FULL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DefaultContractPrivacyGuardTest {
    private final DefaultContractPrivacyGuard guard = new DefaultContractPrivacyGuard(new QuestionRedactor());

    private RedactedContractInput redact(String text) {
        return guard.redact(new ContractReviewRequest("private-client-id", text, FULL, "CN"));
    }

    @Test
    void foldsWidthAndConnectorsBeforeApplyingBaseRedactorEvenWithoutLabels() {
        var input = redact("１１０１０１　１９９００１０１－１２３Ｘ，１３８‑００１３ ８０００，６２２２ ０２００—００００ ００００ １２３。");
        assertThat(input.redactedText()).isEqualTo("[REDACTED_IDENTITY]，[REDACTED_MOBILE]，[REDACTED_BANK_CARD]。");
        assertThat(input.privacyAudit()).isEqualTo(new RedactedContractInput.PrivacyAudit(3, true));
    }

    @Test
    void masksBothPartiesAndRepeatedNamesWithoutLosingAdjacentTerms() {
        var input = redact("""
                甲方（用人单位）：星河示例科技有限公司，住所：青禾市南区春风路19号。法定代表人：王小林
                乙方（劳动者）：欧阳小明，住址：晨星街道山河小区三单元201室，身份证号码：11010119900101123X
                联系人：陈 某某，邮箱：foo.bar+one＠example．com，统一社会信用代码：９１１１０１０１ＭＡ１２３ＡＢＣＤＥ。
                欧阳小明向王小林报告。工作地点：北京市海淀区合成路68号；合同期限为三年。
                """);
        assertThat(input.redactedText()).doesNotContain("星河", "青禾", "春风", "欧阳", "山河", "王小", "陈",
                "foo", "example", "110101", "911101", "123ABC", "海淀", "合成路", "私密", "private-client-id")
                .contains("甲方", "乙方", "工作地点", "合同期限为三年");
        assertThat(input.scope()).isEqualTo(FULL);
        assertThat(input.paragraphs()).hasSize(4);
        assertThat(input.privacyAudit().redactionCount()).isGreaterThanOrEqualTo(10);
    }

    @Test
    void handlesFreeTextCompaniesSignaturesAddressesAndBankInformation() {
        var input = redact("晨光测试股份有限公司与劳动者张小安签订本合同。现住在小河市西区晴天路8号。"
                + "签字：Lee Doe，开户行：青山银行测试支行，账号：1234-5678-9000。mail+1@invalid.test");
        assertThat(input.redactedText()).doesNotContain("晨光", "张小", "晴天", "Lee", "Doe", "青山",
                "1234", "mail", "invalid");
    }

    @Test
    void extractsOnlyLocalNumericFactsAndRemovesSalaryFromAllExternalFields() throws Exception {
        var input = redact("劳动合同期限为二年六个月，试用期三个月；离职后竞业限制期限为两年。\n"
                + "月薪为人民币１２，３４５．６７元，试用期工资为人民币捌仟零陆拾元整。违约金伍万元。");
        var facts = input.localFacts();
        assertThat(facts.termMonths()).isEqualTo(30);
        assertThat(facts.openEnded()).isFalse();
        assertThat(facts.probationMonths()).isEqualTo(3);
        assertThat(facts.nonCompeteMonths()).isEqualTo(24);
        assertThat(facts.monthlySalary()).isEqualByComparingTo("12345.67");
        assertThat(facts.probationSalary()).isEqualByComparingTo("8060");
        for (String value : new String[] {input.toString(), facts.toString(), new ObjectMapper().writeValueAsString(input)}) {
            assertThat(value).doesNotContain("345", "１２", "捌仟", "伍万", "8060", "private-client-id", "localFacts");
        }
        assertThat(input.redactedText()).contains("月薪", "试用期工资", "违约金");
    }

    @Test
    void recognizesOpenEndedHalfYearAndPlainAmountsWithoutACurrencySuffix() {
        var facts = redact("无固定期限劳动合同，试用期半年，试用期月薪6500，转正后月工资为8 500。").localFacts();
        assertThat(facts.openEnded()).isTrue();
        assertThat(facts.termMonths()).isNull();
        assertThat(facts.probationMonths()).isEqualTo(6);
        assertThat(facts.monthlySalary()).isEqualByComparingTo("8500");
        assertThat(facts.probationSalary()).isEqualByComparingTo("6500");
    }

    @Test
    void doesNotInferAmountsFromDatesPercentagesConflictingOrUnrelatedTerms() {
        var facts = redact("每月工资于15日发放，试用期工资为转正工资的80%。年终奖9000元。"
                + "甲方按月缴纳社保。合同期限1年，合同期限2年。").localFacts();
        assertThat(facts.termMonths()).isNull();
        assertThat(facts.probationMonths()).isNull();
        assertThat(facts.monthlySalary()).isNull();
        assertThat(facts.probationSalary()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"月薪 7,654.32", "试用期工资七千六百五十四元", "基本薪资人民币柒仟陆佰伍拾肆圆整",
            "乙方每月领取￥７６５４", "奖金7654", "竞业补偿 7654 元/月", "工资为7.654k", "工资 7654 至 8721 元"})
    void masksSalaryVariantsAndRanges(String text) {
        assertThat(redact(text).redactedText()).doesNotContain("7", "７", "七", "柒", "654", "8721");
    }

    @Test
    void protectsSignatoriesOutsideColonSeparatedForms() {
        var masked = redact("乙方（劳动者）林小河，护照号：A000001，家住白石市云星路六号。\n"
                + "航宇示例有限公司与李小星签订劳动合同。宋小云，身份证号：11010119900101123X。\n"
                + "【姓名】徐小青，【地址】测试市星河路十号。林小河到岗。").redactedText();
        assertThat(masked).doesNotContain("林小河", "白石", "李小星", "航宇", "宋小云", "A000001", "徐小青", "星河");
    }

    @Test
    void keepsMaskingIdempotentWithinOnePassAndDoesNotRetainAliasesAcrossRequests() {
        String masked = redact("法定代表人（负责人）李示例，乙方（劳动者）周小河。"
                + "身份证号为11010119900101123X，手机号为13800138000。工资为2 万至3 万元。").redactedText();
        assertThat(masked).contains("[REDACTED_IDENTITY]", "[REDACTED_MOBILE]")
                .doesNotContain("李示例", "周小河", "[姓名[", "2 万", "3 万", "3 [金额]");
        assertThat(redact("合同期限一年。").privacyAudit().redactionCount()).isZero();
    }

    @Test
    void handlesTheFullTextLimitWithNoRecursiveOrUnboundedNumericMatch() {
        String text = "合同期限为三年。" + "工资".repeat(9996);
        assertThat(redact(text).redactedText()).isEqualTo(text);
        assertThat(redact("月薪 1" + " ".repeat(19990) + "200 元").redactedText()).doesNotContain("200");
    }

    @Test
    void recognizesReversedDurationsOnlyWhenTheyDescribeContractOrProbation() {
        var facts = redact("双方订立为期两年的固定期限劳动合同。其中前六个月为试用期。").localFacts();
        assertThat(facts.termMonths()).isEqualTo(24);
        assertThat(facts.probationMonths()).isEqualTo(6);
        var alternative = redact("聘期十个月，到岗起头两个月作为试用期。").localFacts();
        assertThat(alternative.termMonths()).isEqualTo(10);
        assertThat(alternative.probationMonths()).isEqualTo(2);
        assertThat(redact("为期三年的服务期。").localFacts().termMonths()).isNull();
        assertThat(redact("试用期一个月，前三个月为试用期。").localFacts().probationMonths()).isNull();
    }

    @Test
    void usesOnlyExactWholeMonthsForExplicitInclusiveContractDates() {
        assertThat(redact("合同期限自２０２４年１月１日起至２０２６年１２月３１日止。").localFacts().termMonths())
                .isEqualTo(36);
        assertThat(redact("合同自2024-02-01至2024-02-29。").localFacts().termMonths()).isOne();
        assertThat(redact("合同期限自2024年2月1日至2024年3月9日。").localFacts().termMonths()).isNull();
        assertThat(redact("合同期限自2024年2月30日至2025年2月28日。").localFacts().termMonths()).isNull();
    }

    @Test
    void masksNamesInParenthesesAndKeepsFieldLabelsButNotTheirValues() {
        String masked = redact("甲方（上海澄海科技公司）：何小民，乙方（吴小陈）：吴小陈。\n"
                + "李小林（以下简称乙方）与青山科技公司签订合同。员工王小蓝同意入职。\n"
                + "姓 名：宋 小新；家住青云市合成区青石街29号。").redactedText();
        assertThat(masked).contains("甲方", "乙方").doesNotContain("上海", "澄海", "何小", "吴小", "李小",
                "青山", "王小", "小新", "青云", "合成", "青石", "29号");
    }

    @Test
    void doesNotLoseAdjacentTermsWhenRedactingTableStyleFields() {
        String masked = redact("甲方（用人单位）：青松科技有限公司 住所：海星市 法定代表人：陈明 乙方：赵明\n"
                + "工作地点：秀山市 月薪：九千元 试用期：二个月 第一条 工作内容：研发。\n"
                + "乙方 应依法享受带薪年休假。甲方 应为乙方缴纳社保。").redactedText();
        assertThat(masked).contains("住所", "法定代表人", "乙方", "工作地点", "月薪", "试用期", "第一条", "工作内容",
                "带薪年休假", "缴纳社保").doesNotContain("青松", "海星市", "陈明", "赵明", "秀山", "九千");
    }

    @Test
    void masksNumbersButKeepsPayRatiosAndDates() {
        String masked = redact("工资为转正工资的80%，月薪1.5-2万元，绩效2k至3k，发薪日为每月15日。"
                + "大写金额壹万贰仟叁佰元伍角整。").redactedText();
        assertThat(masked).contains("80%", "15日").doesNotContain("1.5", "2万", "2k", "3k", "壹", "贰", "伍");
    }

    @Test
    void leavesAmbiguousDurationsRangesAndNonMonthlyRatesUnknown() {
        var facts = redact("试用期二三个月，竞业限制一至两年。日工资为300元，月薪5000元至7000元。"
                + "试用期工资为80%。").localFacts();
        assertThat(facts.probationMonths()).isNull();
        assertThat(facts.nonCompeteMonths()).isNull();
        assertThat(facts.monthlySalary()).isNull();
        assertThat(facts.probationSalary()).isNull();
    }

    @Test
    void separatesProbationAndRegularPayAndUnderstandsShortScaleNotation() {
        var facts = redact("劳动合同为期一年半。试用期为两个月，试用期间，月工资为6.5k，转正后月薪1.2万。").localFacts();
        assertThat(facts.termMonths()).isEqualTo(18);
        assertThat(facts.probationMonths()).isEqualTo(2);
        assertThat(facts.monthlySalary()).isEqualByComparingTo("12000");
        assertThat(facts.probationSalary()).isEqualByComparingTo("6500");
    }

    @Test
    void retainsOrdinaryTextAndReindexesNonemptyParagraphsInRedactedUtf16() {
        var input = redact("  𠮷合同期限为两年。\r\n \t\n月薪8300元。\r甲方为乙方缴纳社保。 ");
        assertThat(input.redactedText()).contains("𠮷合同期限为两年。", "甲方为乙方缴纳社保。").doesNotContain("8300");
        assertThat(input.paragraphs()).hasSize(3);
        assertThat(input.paragraphs().get(0).endOffset() - input.paragraphs().get(0).startOffset())
                .isEqualTo("𠮷合同期限为两年。".length());
        for (var p : input.paragraphs()) {
            assertThat(input.redactedText().substring(p.startOffset(), p.endOffset())).doesNotContain("\n").isNotBlank();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"\u0000", "\u200b", "\u202e", "\ud800", "\ufffd", "138.0013.8000",
            "user@bad", "123456789012345678901234", "姓名：\n未明确分隔的测试值", "1三8四56七890一",
            "手机号：13800\n138000", "6_2_2_2_0_2_0_0_0_0_0_0_0_0_0_0", "乙方（劳动者）：\n示例姓名",
            "工资为１⓪００元", "姓名：张小蓝\u2060", "乙方（王小明", "银行卡号：\n6222020000000000"})
    void failsClosedWithOnlyTheFixedPublicError(String bad) {
        assertThatThrownBy(() -> redact("secret-content" + bad))
                .isInstanceOfSatisfying(ContractReviewErrorCode.Failure.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ContractReviewErrorCode.PRIVACY_BLOCKED);
                    assertThat(failure.code().httpStatus().value()).isEqualTo(422);
                    assertThat(failure.getMessage()).isEqualTo(failure.code().message());
                    assertThat(failure.toString()).doesNotContain("secret-content");
                    assertThat(failure.getCause()).isNull();
                });
    }

    @Test
    void blocksOversizeUnparsedIdentityFields() {
        assertThatThrownBy(() -> redact("乙方：" + "张某".repeat(100)))
                .isInstanceOfSatisfying(ContractReviewErrorCode.Failure.class,
                        failure -> assertThat(failure.code()).isEqualTo(ContractReviewErrorCode.PRIVACY_BLOCKED));
    }

    @Test
    void baseRedactionErrorsAreSanitizedWithoutRetainingCause() {
        var failing = new DefaultContractPrivacyGuard(new QuestionRedactor() {
            @Override public String redact(String text) { throw new IllegalStateException(text); }
        });
        assertThatThrownBy(() -> failing.redact(new ContractReviewRequest("id", "secret-content", FULL, "CN")))
                .isInstanceOfSatisfying(ContractReviewErrorCode.Failure.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ContractReviewErrorCode.PRIVACY_BLOCKED);
                    assertThat(failure.getCause()).isNull();
                    assertThat(failure.toString()).doesNotContain("secret-content");
                });
    }
}
