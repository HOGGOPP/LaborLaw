package com.laborlaw.ragkbdemo.contract.extract;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractionResult;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractor;
import com.laborlaw.ragkbdemo.contract.api.ContractClause;
import com.laborlaw.ragkbdemo.contract.api.ContractClause.Category;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest.Scope;
import com.laborlaw.ragkbdemo.contract.api.RedactedContractInput;
import com.laborlaw.ragkbdemo.contract.api.ReviewTrace.ReasonCode;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.laborlaw.ragkbdemo.contract.api.ReviewTrace.ReasonCode.*;

public final class DefaultClauseExtractor implements ClauseExtractor {
    private static final int MAX_FRAGMENTS = 8;
    private static final int MAX_FRAGMENT_LENGTH = 512;

    /** Model adapters must bind fragments as untrusted data, separate from fixed instructions, and cap time to budget. */
    @FunctionalInterface
    public interface Classifier {
        List<Category> classify(List<Fragment> fragments, RequestBudget budget);
    }

    public record Fragment(String redactedExcerpt) {
        @Override public String toString() { return "Fragment[private]"; }
    }

    private final Classifier classifier;

    public DefaultClauseExtractor() { this(null); }

    public DefaultClauseExtractor(Classifier classifier) { this.classifier = classifier; }

    @Override
    public ClauseExtractionResult extract(RedactedContractInput input, RequestBudget budget) {
        checkBudget(budget);
        long started = System.nanoTime();
        var scanner = new ClauseSegments();
        List<ContractClause> clauses = scanner.scan(input, budget);
        List<ReasonCode> warnings = new ArrayList<>();
        if (clauses.isEmpty()) warnings.add(NO_CLAUSES);
        else if (scanner.uncertain()) warnings.add(LOW_CONFIDENCE);
        checkBudget(budget);
        if (classifier != null && scanner.uncertain() && !ClauseSegments.hasInstructions(input.redactedText())) {
            classify(clauses, warnings, budget);
        }
        List<ContractClause.MandatoryKey> missing = input.scope() == Scope.FULL && warnings.isEmpty()
                ? MandatoryTerms.missing(input) : List.of();
        checkBudget(budget);
        return new ClauseExtractionResult(clauses, missing, warnings, input.scope(),
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
    }

    // One bounded call. No request metadata, facts, IDs, offsets or arbitrary model text cross this interface.
    private void classify(List<ContractClause> clauses, List<ReasonCode> warnings, RequestBudget budget) {
        List<Integer> positions = new ArrayList<>();
        List<Fragment> data = new ArrayList<>();
        for (int i = 0; i < clauses.size() && data.size() < MAX_FRAGMENTS; i++) {
            var c = clauses.get(i);
            if (c.category() == Category.OTHER && c.mandatoryKey() == null
                    && c.redactedExcerpt().length() <= MAX_FRAGMENT_LENGTH) {
                positions.add(i);
                data.add(new Fragment(c.redactedExcerpt()));
            }
        }
        if (data.isEmpty()) return;
        checkBudget(budget);
        List<Category> result = new ArrayList<>(data.size());
        try {
            List<?> response = classifier.classify(List.copyOf(data), budget);
            checkBudget(budget);
            if (response == null || response.size() != data.size()) {
                warnings.add(INVALID_OUTPUT);
                return;
            }
            // Validate the whole batch before changing any clause, including values from raw JSON lists.
            for (int i = 0; i < data.size(); i++) {
                if (!(response.get(i) instanceof Category category)) {
                    warnings.add(INVALID_OUTPUT);
                    return;
                }
                result.add(category);
            }
        } catch (ContractReviewErrorCode.Failure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            warnings.add(GENERATION_FAILED);
            return;
        }
        for (int i = 0; i < positions.size(); i++) {
            int position = positions.get(i);
            ContractClause c = clauses.get(position);
            Category category = result.get(i);
            if (category != Category.OTHER) {
                clauses.set(position, new ContractClause(c.clauseId(), ClauseTopics.title(category), category,
                        c.paragraphIndex(), c.startOffset(), c.endOffset(), c.redactedExcerpt(), 0.55, null));
            }
        }
    }

    static void checkBudget(RequestBudget budget) {
        if (budget.remainingMillis() == 0) throw ContractReviewErrorCode.BUDGET_EXCEEDED.failure();
    }
}
