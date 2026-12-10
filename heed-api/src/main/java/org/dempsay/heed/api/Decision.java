package org.dempsay.heed.api;

import java.util.Objects;

/**
 * The scheduler's full decision for one instant (PRD 5.2, FR-2).
 *
 * <p>Besides the {@link PromptPolicy}, the decision carries the away
 * window when the policy is {@link PromptPolicy#AWAY_RECOVERY}, so the
 * agent can phrase the recovery question over the window the machine was
 * away. The window is {@code null} for every other policy.
 *
 * @param policy prompt policy for this instant
 * @param awayWindow window the machine was away, or {@code null} unless
 *     the policy is away-recovery
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public record Decision(PromptPolicy policy, PresenceWindow awayWindow) {

    public Decision {
        Objects.requireNonNull(policy, "policy");
        if (Objects.nonNull(awayWindow) && policy != PromptPolicy.AWAY_RECOVERY) {
            throw new IllegalArgumentException(
                    "awayWindow is only set when the policy is away-recovery");
        }
    }
}
