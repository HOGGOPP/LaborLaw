package com.laborlaw.ragkbdemo.contract.audit;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewCitation;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker;
import com.laborlaw.ragkbdemo.entity.KbChunkRef;
import com.laborlaw.ragkbdemo.entity.KbDocumentVersion;
import com.laborlaw.ragkbdemo.entity.KbLegacyImportLink;
import com.laborlaw.ragkbdemo.entity.KnowledgeDocument;
import com.laborlaw.ragkbdemo.entity.LegalDocument;
import com.laborlaw.ragkbdemo.mapper.KbChunkRefMapper;
import com.laborlaw.ragkbdemo.mapper.KbDocumentVersionMapper;
import com.laborlaw.ragkbdemo.mapper.KbLegacyImportLinkMapper;
import com.laborlaw.ragkbdemo.mapper.KnowledgeDocumentMapper;
import com.laborlaw.ragkbdemo.mapper.LegalDocumentMapper;
import com.laborlaw.ragkbdemo.service.EsIndexService;
import com.laborlaw.ragkbdemo.service.EsIndexService.LegalKnowledgeChunk;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Stateless. Each checkpoint performs fresh reads, including when the same citation was valid before generation. */
public final class ParagraphValidityChecker implements LegalValidityChecker {
    private final KnowledgeDocumentMapper documents;
    private final KbDocumentVersionMapper versions;
    private final KbChunkRefMapper chunks;
    private final KbLegacyImportLinkMapper links;
    private final LegalDocumentMapper sources;
    private final EsIndexService splitter;

    public ParagraphValidityChecker(KnowledgeDocumentMapper documents, KbDocumentVersionMapper versions,
                                    KbChunkRefMapper chunks, KbLegacyImportLinkMapper links,
                                    LegalDocumentMapper sources, EsIndexService splitter) {
        this.documents = Objects.requireNonNull(documents);
        this.versions = Objects.requireNonNull(versions);
        this.chunks = Objects.requireNonNull(chunks);
        this.links = Objects.requireNonNull(links);
        this.sources = Objects.requireNonNull(sources);
        this.splitter = Objects.requireNonNull(splitter);
    }

    @Override
    public Verdict check(ContractReviewCitation citation, LocalDate asOfDate, Checkpoint checkpoint) {
        if (citation == null) return Verdict.UNKNOWN;
        return checkAll(List.of(citation), asOfDate, checkpoint).get(citation);
    }

    public Map<ContractReviewCitation, Verdict> checkAll(Collection<ContractReviewCitation> citations,
                                                       LocalDate asOfDate, Checkpoint checkpoint) {
        if (citations.isEmpty()) return Map.of();
        Map<ContractReviewCitation, Verdict> results = new HashMap<>();
        citations.forEach(c -> results.put(c, Verdict.UNKNOWN));
        if (asOfDate == null || checkpoint == null) return Map.copyOf(results);
        try {
            Set<Long> ids = citations.stream().map(ContractReviewCitation::documentVersionId).collect(Collectors.toSet());
            Map<Long, VersionEvidence> evidence = load(ids);
            results.replaceAll((citation, unknown) -> {
                VersionEvidence source = evidence.get(citation.documentVersionId());
                return source == null ? unknown : source.check(citation, asOfDate);
            });
        } catch (ContractReviewErrorCode.Failure failure) {
            throw failure;
        } catch (RuntimeException unavailable) {
            // Discard a partially read snapshot. Never disclose SQL, source data or exception text.
            results.replaceAll((citation, ignored) -> Verdict.UNKNOWN);
        }
        return Map.copyOf(results);
    }

    private Map<Long, VersionEvidence> load(Set<Long> ids) {
        List<KbDocumentVersion> selected = versions.selectByIds(ids);
        Set<Long> documentIds = selected.stream().map(KbDocumentVersion::getDocumentId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        if (documentIds.isEmpty()) return Map.of();

        Map<Long, KnowledgeDocument> docs = index(documents.selectByIds(documentIds), KnowledgeDocument::getId);
        Map<Long, KbLegacyImportLink> byDocument = index(links.selectList(new QueryWrapper<KbLegacyImportLink>()
                .in("document_id", documentIds)), KbLegacyImportLink::getDocumentId);
        Set<Long> sourceIds = byDocument.values().stream().map(KbLegacyImportLink::getLegacyDocumentId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        if (sourceIds.isEmpty()) return Map.of();
        Map<Long, LegalDocument> originals = index(sources.selectByIds(sourceIds), LegalDocument::getId);
        Map<Long, List<KbChunkRef>> refs = chunks.selectList(new QueryWrapper<KbChunkRef>()
                        .in("document_version_id", ids).eq("status", "ACTIVE"))
                .stream().collect(Collectors.groupingBy(KbChunkRef::getDocumentVersionId));

        Map<Long, VersionEvidence> evidence = new HashMap<>();
        for (KbDocumentVersion version : selected) {
            KnowledgeDocument document = docs.get(version.getDocumentId());
            KbLegacyImportLink link = byDocument.get(version.getDocumentId());
            if (document == null || link == null || !version.getId().equals(document.getCurrentVersionId())
                    || !"CN".equals(document.getJurisdictionCode()) || !"PUBLISHED".equals(document.getStatus())
                    || !"APPROVED".equals(version.getReviewStatus()) || version.getEffectiveDate() == null) continue;
            LegalDocument original = originals.get(link.getLegacyDocumentId());
            String title = LegalProvisions.title(document.getTitle());
            if (original == null || original.getRawText() == null
                    || !title.equals(LegalProvisions.title(original.getSourceTitle()))
                    || !sha256(original.getRawText()).equalsIgnoreCase(version.getContentSha256())) continue;

            // The manifest uses an abbreviated title. Its dataset identity must never bypass the repeal gate.
            String dataset = LegalProvisions.title(original.getGroupCode());
            if ((LegalProvisions.FIRST.equals(dataset) || LegalProvisions.SECOND.equals(dataset))
                    && !title.equals(dataset)) continue;

            // Match the exact split used at ingestion, not a hash of the shorter public quote.
            Map<Integer, LegalKnowledgeChunk> split = index(splitter.splitLegalDocument(original.getRawText()),
                    LegalKnowledgeChunk::chunkIndex);
            List<VerifiedChunk> verified = refs.getOrDefault(version.getId(), List.of()).stream()
                    .filter(ref -> "ACTIVE".equals(ref.getStatus()))
                    .map(ref -> verifyChunk(ref, split.get(ref.getChunkNo())))
                    .filter(Objects::nonNull).toList();
            evidence.put(version.getId(), new VersionEvidence(title, version, verified));
        }
        return evidence;
    }

    private static VerifiedChunk verifyChunk(KbChunkRef ref, LegalKnowledgeChunk chunk) {
        if (chunk == null || !sha256(chunk.content()).equalsIgnoreCase(ref.getContentSha256())) return null;
        int article = LegalProvisions.article(chunk.articleNo());
        if (article < 1 || article != LegalProvisions.article(ref.getArticleNo())) return null;
        Integer paragraph = ref.getParagraphNo() == null ? null : LegalProvisions.number(ref.getParagraphNo(), "款");
        return new VerifiedChunk(article, paragraph, chunk.articleNo(), chunk.content());
    }

    private record VerifiedChunk(int article, Integer paragraph, String heading, String text) { }

    private record VersionEvidence(String title, KbDocumentVersion version, List<VerifiedChunk> chunks) {
        Verdict check(ContractReviewCitation citation, LocalDate date) {
            if (!title.equals(LegalProvisions.title(citation.sourceTitle()))
                    || !version.getEffectiveDate().equals(citation.effectiveDate())) return Verdict.UNKNOWN;
            if (date.isBefore(version.getEffectiveDate())) return Verdict.NOT_YET_EFFECTIVE;
            if ("REPEALED".equals(version.getValidityStatus())) return Verdict.REPEALED;
            // Same inclusive interval as LegalRetrievalService.
            if ("EXPIRED".equals(version.getValidityStatus())
                    || (version.getExpiryDate() != null && date.isAfter(version.getExpiryDate()))) return Verdict.EXPIRED;
            if (!"EFFECTIVE".equals(version.getValidityStatus())) return Verdict.UNKNOWN;

            int article = LegalProvisions.article(citation.articleNo());
            VerifiedChunk matching = null;
            for (VerifiedChunk chunk : chunks) {
                if (chunk.article() != article || !chunk.text().contains(citation.quote())) continue;
                if (matching != null) return Verdict.AMBIGUOUS;
                matching = chunk;
            }
            if (matching == null) return Verdict.UNKNOWN;
            if (matching.paragraph() != null && !matching.paragraph().equals(citation.paragraphNo())) {
                return Verdict.AMBIGUOUS;
            }
            return LegalProvisions.locate(citation, matching.heading(), matching.text(), date);
        }
    }

    private static <T, K> Map<K, T> index(List<T> values, Function<T, K> key) {
        return values.stream().collect(Collectors.toMap(key, Function.identity()));
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
