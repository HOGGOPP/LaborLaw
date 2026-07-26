package com.laborlaw.ragkbdemo.local;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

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
        });
    }
}
