package dev.mars.agent.runner;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.Optional;

/**
 * A check the runner makes whenever the agent asks to stop: a {@code FINISH},
 * or a command with {@code stop: true}. Modelled on Claude Code's Stop hooks:
 * a hook that blocks gives a reason, the reason is shown to the model, and
 * the agent carries on instead of stopping. The turn limit still applies, so
 * a hook that never lets go ends the case with the turn-limit error.
 *
 * <p>Hooks hold rules the model must not be trusted to follow on its own.
 * They are domain logic, so they are supplied by the application; the
 * runner only calls them.
 */
@FunctionalInterface
public interface StopHook {

  /**
   * Decides whether the agent may stop now.
   *
   * @param event the event the agent was invoked for
   * @param trail every turn so far, including the one asking to stop; each
   *              entry has a {@code command} and, for tools and skills, a
   *              {@code toolResult}
   * @return empty to let the agent stop, or the reason it must continue,
   *         written for the model
   */
  Optional<String> check(JsonObject event, JsonArray trail);
}
