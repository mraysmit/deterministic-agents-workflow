package dev.mars.agent.runner;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.Optional;

/**
 * A check the runner makes before it invokes a tool, after the call has
 * passed the allow-list and its schema. Modelled on Claude Code's PreToolUse
 * hooks: a hook that blocks gives a reason, the tool is not invoked, and the
 * model gets the reason as the call's error result so it can correct the
 * call. Nothing the tool would have done happens.
 *
 * <p>Use it for rules about a call that a schema cannot express, such as an
 * argument that must agree with an earlier call. Hooks are domain logic, so
 * they are supplied by the application; the runner only calls them.
 */
@FunctionalInterface
public interface PreToolHook {

  /**
   * Decides whether the tool call may go ahead.
   *
   * @param tool  the tool's name
   * @param args  the call's arguments, already valid against the tool's schema
   * @param trail every earlier turn; each entry has a {@code command} and, for
   *              tools and skills, a {@code toolResult}
   * @return empty to allow the call, or the reason it is refused, written for
   *         the model
   */
  Optional<String> check(String tool, JsonObject args, JsonArray trail);
}
