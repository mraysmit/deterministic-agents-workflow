package dev.mars.agent.config;

import dev.mars.agent.hook.TicketRequiredStopHook;
import dev.mars.agent.runner.StopHook;

import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Resolves the stop-hook aliases under {@code agent.stopHooks} in YAML.
 *
 * <h2>Supported aliases</h2>
 * <table>
 *   <tr><th>Alias</th><th>Class</th><th>Needs tools</th></tr>
 *   <tr>
 *     <td>{@code ticket-required}</td>
 *     <td>{@link TicketRequiredStopHook}</td>
 *     <td>{@code case.classify}, {@code case.raiseTicket}</td>
 *   </tr>
 * </table>
 *
 * <p>A hook that demands a tool the agent may not call would block until the
 * turn limit, so each hook's tools must be among the agent's allowed tools.
 */
public final class StopHookFactory {

  private static final Logger LOG = Logger.getLogger(StopHookFactory.class.getName());

  private StopHookFactory() {}

  /**
   * Creates the stop hooks, in configuration order.
   *
   * @param aliases      the configured aliases
   * @param allowedTools the tools the agent may call
   * @throws IllegalArgumentException for an unknown alias, or a hook whose
   *                                  tools the agent may not call
   */
  public static List<StopHook> create(List<String> aliases, Set<String> allowedTools) {
    return aliases.stream().map(alias -> create(alias, allowedTools)).toList();
  }

  private static StopHook create(String alias, Set<String> allowedTools) {
    StopHook hook = switch (alias) {
      case "ticket-required" -> {
        requireTools(alias, allowedTools, TicketRequiredStopHook.CLASSIFY_TOOL,
            TicketRequiredStopHook.TICKET_TOOL);
        yield new TicketRequiredStopHook();
      }
      default -> throw new IllegalArgumentException("Unknown stop hook: " + alias);
    };
    LOG.info("Created stop hook: " + alias);
    return hook;
  }

  private static void requireTools(String alias, Set<String> allowedTools, String... needed) {
    for (String tool : needed) {
      if (!allowedTools.contains(tool)) {
        throw new IllegalArgumentException("Stop hook " + alias + " needs the agent to be "
            + "allowed tool " + tool + " (allowed: " + allowedTools + ")");
      }
    }
  }
}
