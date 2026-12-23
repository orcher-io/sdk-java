package io.orcher;

/** What one call to a model used, from {@link TaskContext#recordUsage}. */
public interface UsageRecord {
    /** Why the model stopped, as its provider names it. The last one recorded is kept. */
    UsageRecord finishReason(String reason);

    /**
     * What the call cost, in the main unit of the currency: {@code cost(0.0041, "USD")} is $0.0041.
     * It is exact to a millionth. Every cost of one attempt is in the same currency.
     *
     * @param currency an ISO 4217 code
     */
    UsageRecord cost(double amount, String currency);
}
