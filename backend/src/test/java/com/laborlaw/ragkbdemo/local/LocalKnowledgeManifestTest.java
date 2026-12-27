package com.laborlaw.ragkbdemo.local;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalKnowledgeManifestTest {

    @Test
    void loadsExactlyTheEightFixedDatasetsWithUniqueKeysAndFiles() {
        LocalKnowledgeManifest manifest =
                new LocalKnowledgeManifest(new ObjectMapper());

        List<LocalKnowledgeManifest.Entry> entries = manifest.entries();

        assertThat(entries)
                .extracting(LocalKnowledgeManifest.Entry::key)
                .containsExactly(
                        "labor-contract-law",
                        "labor-law",
                        "labor-dispute-arbitration",
                        "labor-contract-regulation",
                        "work-injury-insurance",
                        "social-insurance-law",
                        "labor-dispute-interpretation-1",
                        "labor-dispute-interpretation-2")
                .doesNotHaveDuplicates();
        assertThat(entries)
                .extracting(LocalKnowledgeManifest.Entry::file)
                .containsExactly(
                        "LaborContractLaw.json",
                        "LaborLaw.json",
                        "LawonMediationandArbitrationofLaborDisputes.json",
                        "Regulation.json",
                        "RegulationsonWorkInjuryInsurance.json",
                        "TheSocialInsuranceLaw.json",
                        "explanation1.json",
                        "explanation2.json")
                .doesNotHaveDuplicates();
        assertThat(entries).hasSize(8);
        assertThat(entries).allSatisfy(entry -> {
            assertThat(entry.title()).isNotBlank();
            assertThat(entry.docType()).isNotBlank();
            assertThat(entry.topics()).isNotBlank();
            assertThat(entry.effectiveStatus()).isEqualTo("EFFECTIVE");
            assertThat(entry.versionLabel()).isNotBlank();
            assertThat(entry.publishedDate()).isNotNull();
            assertThat(entry.effectiveFrom()).isNotNull();
            assertThat(entry.effectiveTo()).isNull();
        });
        assertThat(entries)
                .extracting(LocalKnowledgeManifest.Entry::effectiveFrom)
                .containsExactly(
                        LocalDate.of(2013, 7, 1),
                        LocalDate.of(2018, 12, 29),
                        LocalDate.of(2008, 5, 1),
                        LocalDate.of(2008, 9, 18),
                        LocalDate.of(2011, 1, 1),
                        LocalDate.of(2018, 12, 29),
                        LocalDate.of(2021, 1, 1),
                        LocalDate.of(2025, 9, 1));
        assertThat(entries)
                .filteredOn(entry -> "work-injury-insurance".equals(entry.key()))
                .singleElement()
                .satisfies(entry -> {
                    assertThat(entry.versionLabel()).isEqualTo("2010-rev");
                    assertThat(entry.publishedDate()).isEqualTo(LocalDate.of(2010, 12, 20));
                    assertThat(entry.effectiveFrom()).isEqualTo(LocalDate.of(2011, 1, 1));
                });
    }

    @Test
    void supportsEntriesWithoutOptionalVersionMetadata() throws Exception {
        LocalKnowledgeManifest.Entry legacy = new ObjectMapper().readValue(
                """
                        {"key":"k","file":"f.json","title":"t","docType":"LAW","topics":"x","effectiveStatus":"EFFECTIVE"}
                        """,
                LocalKnowledgeManifest.Entry.class);

        assertThat(legacy.versionLabel()).isNull();
        assertThat(legacy.publishedDate()).isNull();
        assertThat(legacy.effectiveFrom()).isNull();
        assertThat(legacy.effectiveTo()).isNull();
        assertThat(legacy.versionMetadata().isEmpty()).isTrue();

        assertThatThrownBy(() -> new LocalKnowledgeManifest.VersionMetadata(
                "bad",
                LocalDate.of(2020, 1, 1),
                LocalDate.of(2020, 6, 1),
                LocalDate.of(2020, 5, 31)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
