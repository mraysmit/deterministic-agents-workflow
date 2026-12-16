package dev.mars.agent.config;

import dev.mars.agent.hook.ClassificationFollowsDataHook;
import dev.mars.agent.hook.TicketMatchesClassificationHook;
import dev.mars.agent.runner.PreToolHook;

import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Resolves the pre-tool hook aliases under {@code agent.preToolHooks} in YAML.
 *
 * <h2>Supported aliases</h2>
 * <table>
 *   <tr><th>Alias</th><th>Class</th><th>Needs tools</th></tr>
 *   <tr>
 *     <td>{@code classification-follows-data}</td>
 *     <td>{@link ClassificationFollowsDataHook}</td>
 *     <td>{@code case.classify}, {@code data.lookup}</td>
 *   </tr>
 *   <tr>
 *     <td>{@code ticket-matches-classification}</td>
 *     <td>{@link TicketMatchesClassificationHook}</td>
 *     <td>{@code case.classify}, {@code case.raiseTicket}</td>
 *   </tr>
 * </table>
 *
 * <p>A hook that requires a tool the agent may not call would refuse calls
 * the agent can never make acceptable, so each hook's tools must be among
 * the agent's allowed tools.
 */
public final class PreToolHookFactory {

  private static final Logger LOG = Logger.getLogger(PreToolHookFactory.class.getName());

  private PreToolHookFactory() {}

  /**
   * Creates the pre-tool hooks, in configuration order.
   *
   * @param aliases      the configured aliases
   * @param allowedTools the tools the agent may call
   * @throws IllegalArgumentException for an unknown alias, or a hook whose
   *                                  tools the agent may not call
   */
  public static List<PreToolHook> create(List<String> aliases, Set<String> allowedTools) {
    return aliases.stream().map(alias -> create(alias, allowedTools)).toList();
  }

  private static PreToolHook create(String alias, Set<String> allowedTools) {
    PreToolHook hook = switch (alias) {
      case "classification-follows-data" -> {
        StopHookFactory.requireTools("Pre-tool hook", alias, allowedTools,
            ClassificationFollowsDataHook.CLASSIFY_TOOL, ClassificationFollowsDataHook.LOOKUP_TOOL);
        yield new ClassificationFollowsDataHook();
      }
      case "ticket-matches-classification" -> {
        StopHookFactory.requireTools("Pre-tool hook", alias, allowedTools,
            TicketMatchesClassificationHook.CLASSIFY_TOOL,
            TicketMatchesClassificationHook.TICKET_TOOL);
        yield new TicketMatchesClassificationHook();
      }
      default -> throw new IllegalArgumentException("Unknown pre-tool hook: " + alias);
    };
    LOG.info("Created pre-tool hook: " + alias);
    return hook;
  }
}
