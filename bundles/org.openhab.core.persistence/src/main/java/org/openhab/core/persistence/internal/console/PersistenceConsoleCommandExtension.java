/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.core.persistence.internal.console;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.io.console.Console;
import org.openhab.core.io.console.ConsoleCommandCompleter;
import org.openhab.core.io.console.StringsCompleter;
import org.openhab.core.io.console.extensions.AbstractConsoleCommandExtension;
import org.openhab.core.io.console.extensions.ConsoleCommandExtension;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.FilterCriteria.Ordering;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.ModifiablePersistenceService;
import org.openhab.core.persistence.PersistenceItemInfo;
import org.openhab.core.persistence.PersistenceService;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.persistence.registry.PersistenceServiceConfiguration;
import org.openhab.core.persistence.registry.PersistenceServiceConfigurationRegistry;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link PersistenceConsoleCommandExtension} provides Karaf console commands to inspect persistence services,
 * persisted items, and query historic item states across all {@link QueryablePersistenceService} add-ons.
 *
 * @author Pauli Anttila - Initial contribution
 */
@NonNullByDefault
@Component(service = ConsoleCommandExtension.class)
public class PersistenceConsoleCommandExtension extends AbstractConsoleCommandExtension
        implements ConsoleCommandCompleter {

    private static final String CMD_SERVICES = "services";
    private static final String CMD_ITEMS = "items";
    private static final String CMD_QUERY = "query";
    private static final String DEFAULT_SERVICE_TOKEN = "default";

    private static final String OPT_FROM = "--from";
    private static final String OPT_FROM_SHORT = "-f";
    private static final String OPT_TO = "--to";
    private static final String OPT_TO_SHORT = "-t";
    private static final String OPT_LIMIT = "--limit";
    private static final String OPT_LIMIT_SHORT = "-n";
    private static final String OPT_PAGE = "--page";
    private static final String OPT_PAGE_SHORT = "-p";
    private static final String OPT_ORDER = "--order";
    private static final String OPT_ORDER_SHORT = "-o";
    private static final String OPT_ALIAS = "--alias";
    private static final String OPT_ALIAS_SHORT = "-a";

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_STATE_DISPLAY_LENGTH = 200;

    private static final DateTimeFormatter OUTPUT_TIMESTAMP_FORMAT = DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm:ssXXX");
    private static final Pattern RELATIVE_TIME_PATTERN = Pattern.compile("^([+-])(\\d+)([smhdw])$");

    private static final StringsCompleter SUBCMD_COMPLETER = new StringsCompleter(
            List.of(CMD_SERVICES, CMD_ITEMS, CMD_QUERY), false);
    private static final StringsCompleter OPTION_COMPLETER = new StringsCompleter(
            List.of(OPT_FROM, OPT_TO, OPT_LIMIT, OPT_PAGE, OPT_ORDER, OPT_ALIAS), false);
    private static final StringsCompleter ORDER_COMPLETER = new StringsCompleter(List.of("asc", "desc"), false);
    private static final StringsCompleter TIME_COMPLETER = new StringsCompleter(List.of("now", "-1h", "-24h", "-7d"),
            false);

    private final Logger logger = LoggerFactory.getLogger(PersistenceConsoleCommandExtension.class);

    private final PersistenceServiceRegistry persistenceServiceRegistry;
    private final PersistenceServiceConfigurationRegistry persistenceServiceConfigurationRegistry;
    private final ItemRegistry itemRegistry;
    private final TimeZoneProvider timeZoneProvider;

    @Activate
    public PersistenceConsoleCommandExtension(final @Reference PersistenceServiceRegistry persistenceServiceRegistry,
            final @Reference PersistenceServiceConfigurationRegistry persistenceServiceConfigurationRegistry,
            final @Reference ItemRegistry itemRegistry, final @Reference TimeZoneProvider timeZoneProvider) {
        super("persistence", "Interact with persistence services and query historic states.");
        this.persistenceServiceRegistry = persistenceServiceRegistry;
        this.persistenceServiceConfigurationRegistry = persistenceServiceConfigurationRegistry;
        this.itemRegistry = itemRegistry;
        this.timeZoneProvider = timeZoneProvider;
    }

    @Override
    public void execute(String[] args, Console console) {
        if (args.length == 0) {
            printUsage(console);
            return;
        }
        String subCmd = args[0].toLowerCase(Locale.ROOT);
        switch (subCmd) {
            case CMD_SERVICES -> {
                if (args.length != 1) {
                    printUsage(console);
                    return;
                }
                listServices(console);
            }
            case CMD_ITEMS -> {
                if (args.length > 2) {
                    printUsage(console);
                    return;
                }
                listItems(args.length == 2 ? args[1] : DEFAULT_SERVICE_TOKEN, console);
            }
            case CMD_QUERY -> {
                if (args.length < 3) {
                    printUsage(console);
                    return;
                }
                query(args, console);
            }
            default -> printUsage(console);
        }
    }

    private void listServices(Console console) {
        List<PersistenceService> services = new ArrayList<>(persistenceServiceRegistry.getAll());
        if (services.isEmpty()) {
            console.println("No persistence services registered.");
            return;
        }
        services.sort(Comparator.comparing(PersistenceService::getId));
        String defaultId = persistenceServiceRegistry.getDefaultId();

        int idWidth = Math.max(services.stream().mapToInt(s -> s.getId().length()).max().orElse(0), 10);
        int labelWidth = Math.max(services.stream()
                .mapToInt(s -> Objects.requireNonNullElse(s.getLabel(null), "").length()).max().orElse(0), 5);
        int capWidth = 21;

        console.println(String.format("%-" + idWidth + "s  %-" + labelWidth + "s  %-" + capWidth + "s  %s",
                "Service ID", "Label", "Capabilities", "Default"));
        console.println(
                "-".repeat(idWidth) + "  " + "-".repeat(labelWidth) + "  " + "-".repeat(capWidth) + "  -------");

        for (PersistenceService service : services) {
            List<String> caps = new ArrayList<>();
            if (service instanceof QueryablePersistenceService) {
                caps.add("queryable");
            }
            if (service instanceof ModifiablePersistenceService) {
                caps.add("modifiable");
            }
            String capStr = caps.isEmpty() ? "-" : String.join(", ", caps);
            String label = Objects.requireNonNullElse(service.getLabel(null), "");
            String defaultMarker = service.getId().equals(defaultId) ? "*" : "";
            console.println(String.format("%-" + idWidth + "s  %-" + labelWidth + "s  %-" + capWidth + "s  %s",
                    service.getId(), label, capStr, defaultMarker));
        }
    }

    private void listItems(String serviceToken, Console console) {
        QueryablePersistenceService service = resolveQueryableService(serviceToken, console);
        if (service == null) {
            return;
        }
        List<PersistenceItemInfo> items;
        try {
            items = new ArrayList<>(service.getItemInfo());
        } catch (UnsupportedOperationException e) {
            console.println("Persistence service '" + service.getId() + "' does not support listing persisted items.");
            return;
        } catch (RuntimeException e) {
            logger.debug("Failed to retrieve item info from persistence service '{}'", service.getId(), e);
            console.println("Failed to retrieve item info from '" + service.getId() + "': " + e.getMessage());
            return;
        }

        if (items.isEmpty()) {
            console.println("No persisted items found in '" + service.getId() + "'.");
            return;
        }

        items.sort(Comparator.comparing(PersistenceItemInfo::getName));
        ZoneId zone = timeZoneProvider.getTimeZone();

        int nameWidth = Math.max(items.stream().mapToInt(i -> i.getName().length()).max().orElse(0), 4);
        int countWidth = 9;
        int tsWidth = 25;

        console.println(String.format("%-" + nameWidth + "s  %" + countWidth + "s  %-" + tsWidth + "s  %s", "Item",
                "Count", "Earliest", "Latest"));
        console.println("-".repeat(nameWidth) + "  " + "-".repeat(countWidth) + "  " + "-".repeat(tsWidth) + "  "
                + "-".repeat(tsWidth));

        for (PersistenceItemInfo info : items) {
            Integer count = info.getCount();
            String countStr = count != null ? count.toString() : "-";
            String earliest = formatDate(info.getEarliest(), zone);
            String latest = formatDate(info.getLatest(), zone);
            console.println(String.format("%-" + nameWidth + "s  %" + countWidth + "s  %-" + tsWidth + "s  %s",
                    info.getName(), countStr, earliest, latest));
        }
    }

    private void query(String[] args, Console console) {
        String serviceToken = args[1];
        String itemName = args[2];

        QueryablePersistenceService service = resolveQueryableService(serviceToken, console);
        if (service == null) {
            return;
        }

        ZoneId zone = timeZoneProvider.getTimeZone();
        ZonedDateTime from = null;
        ZonedDateTime to = null;
        int limit = DEFAULT_LIMIT;
        int page = 0;
        Ordering ordering = Ordering.DESCENDING;
        String explicitAlias = null;

        for (int i = 3; i < args.length; i++) {
            String opt = args[i];
            if (i + 1 >= args.length) {
                console.println("Missing value for option '" + opt + "'.");
                return;
            }
            String val = args[++i];
            switch (opt) {
                case OPT_FROM, OPT_FROM_SHORT -> {
                    from = parseTimestamp(val, zone);
                    if (from == null) {
                        console.println("Invalid --from timestamp '" + val
                                + "'. Supported formats: ISO-8601 (e.g. 2026-12-19, 2026-12-19T10:00:00, 2026-12-19T10:00:00Z), 'now', or relative (e.g. -30m, -24h, -7d, +1h).");
                        return;
                    }
                }
                case OPT_TO, OPT_TO_SHORT -> {
                    to = parseTimestamp(val, zone);
                    if (to == null) {
                        console.println("Invalid --to timestamp '" + val
                                + "'. Supported formats: ISO-8601 (e.g. 2026-12-19, 2026-12-19T10:00:00, 2026-12-19T10:00:00Z), 'now', or relative (e.g. -30m, -24h, -7d, +1h).");
                        return;
                    }
                }
                case OPT_LIMIT, OPT_LIMIT_SHORT -> {
                    try {
                        limit = Integer.parseInt(val);
                        if (limit <= 0) {
                            console.println("Invalid --limit value '" + val + "': must be > 0.");
                            return;
                        }
                    } catch (NumberFormatException e) {
                        console.println("Invalid --limit value '" + val + "': expected an integer.");
                        return;
                    }
                }
                case OPT_PAGE, OPT_PAGE_SHORT -> {
                    try {
                        page = Integer.parseInt(val);
                        if (page < 0) {
                            console.println("Invalid --page value '" + val + "': must be >= 0.");
                            return;
                        }
                    } catch (NumberFormatException e) {
                        console.println("Invalid --page value '" + val + "': expected an integer.");
                        return;
                    }
                }
                case OPT_ORDER, OPT_ORDER_SHORT -> {
                    if ("asc".equalsIgnoreCase(val) || "ascending".equalsIgnoreCase(val)) {
                        ordering = Ordering.ASCENDING;
                    } else if ("desc".equalsIgnoreCase(val) || "descending".equalsIgnoreCase(val)) {
                        ordering = Ordering.DESCENDING;
                    } else {
                        console.println("Invalid --order value '" + val + "': expected 'asc' or 'desc'.");
                        return;
                    }
                }
                case OPT_ALIAS, OPT_ALIAS_SHORT -> explicitAlias = val;
                default -> {
                    console.println("Unknown option '" + opt + "'.");
                    printUsage(console);
                    return;
                }
            }
        }

        if (from != null && to != null && from.isAfter(to)) {
            console.println("Invalid time range: --from (" + OUTPUT_TIMESTAMP_FORMAT.format(from) + ") is after --to ("
                    + OUTPUT_TIMESTAMP_FORMAT.format(to) + ").");
            return;
        }

        if (itemRegistry.get(itemName) == null) {
            console.println("Note: item '" + itemName + "' does not exist in ItemRegistry.");
        }

        FilterCriteria filter = new FilterCriteria();
        filter.setItemName(itemName);
        if (from != null) {
            filter.setBeginDate(from);
        }
        if (to != null) {
            filter.setEndDate(to);
        }
        filter.setOrdering(ordering);
        filter.setPageSize(limit);
        filter.setPageNumber(page);

        String alias = explicitAlias != null ? explicitAlias : resolveConfiguredAlias(service.getId(), itemName);

        List<HistoricItem> displayed = new ArrayList<>();
        boolean truncated = false;
        try {
            Iterable<HistoricItem> results = service.query(filter, alias);
            Iterator<HistoricItem> it = results.iterator();
            while (it.hasNext()) {
                if (displayed.size() >= limit) {
                    truncated = true;
                    break;
                }
                displayed.add(it.next());
            }
        } catch (RuntimeException e) {
            logger.debug("Failed to query persistence service '{}' for item '{}'", service.getId(), itemName, e);
            console.println("Failed to query '" + service.getId() + "' for '" + itemName + "': " + e.getMessage());
            return;
        }

        if (displayed.isEmpty()) {
            console.println("No persisted entries found in '" + service.getId() + "' for '" + itemName + "'.");
            return;
        }

        int tsWidth = 25;
        console.println(String.format("%-" + tsWidth + "s  %s", "Timestamp", "State"));
        console.println("-".repeat(tsWidth) + "  " + "-".repeat(20));

        for (HistoricItem historicItem : displayed) {
            String ts = OUTPUT_TIMESTAMP_FORMAT.format(historicItem.getInstant().atZone(zone));
            String stateStr = formatState(historicItem.getState().toFullString());
            console.println(String.format("%-" + tsWidth + "s  %s", ts, stateStr));
        }

        String entryWord = displayed.size() == 1 ? "entry" : "entries";
        String truncatedNote = truncated ? " (truncated to limit)" : "";
        console.println(String.format("Showing %d %s from '%s' for '%s' (order=%s, page=%d, limit=%d)%s",
                displayed.size(), entryWord, service.getId(), itemName, ordering, page, limit, truncatedNote));
    }

    private @Nullable QueryablePersistenceService resolveQueryableService(String serviceToken, Console console) {
        PersistenceService service;
        if (DEFAULT_SERVICE_TOKEN.equalsIgnoreCase(serviceToken)) {
            service = persistenceServiceRegistry.getDefault();
            if (service == null) {
                console.println("No default persistence service configured.");
                return null;
            }
        } else {
            service = persistenceServiceRegistry.get(serviceToken);
            if (service == null) {
                console.println("Persistence service '" + serviceToken + "' not found.");
                return null;
            }
        }
        if (service instanceof QueryablePersistenceService queryable) {
            return queryable;
        }
        console.println("Persistence service '" + service.getId() + "' does not support queries.");
        return null;
    }

    private @Nullable String resolveConfiguredAlias(String serviceId, String itemName) {
        PersistenceServiceConfiguration config = persistenceServiceConfigurationRegistry.get(serviceId);
        return config != null ? config.getAliases().get(itemName) : null;
    }

    static @Nullable ZonedDateTime parseTimestamp(String input, ZoneId zone) {
        String trimmed = input.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if ("now".equalsIgnoreCase(trimmed)) {
            return ZonedDateTime.now(zone);
        }
        Matcher matcher = RELATIVE_TIME_PATTERN.matcher(trimmed.toLowerCase(Locale.ROOT));
        if (matcher.matches()) {
            long sign = "-".equals(matcher.group(1)) ? -1L : 1L;
            long amount;
            try {
                amount = Long.parseLong(matcher.group(2));
            } catch (NumberFormatException e) {
                return null;
            }
            ChronoUnit unit = switch (matcher.group(3)) {
                case "s" -> ChronoUnit.SECONDS;
                case "m" -> ChronoUnit.MINUTES;
                case "h" -> ChronoUnit.HOURS;
                case "d" -> ChronoUnit.DAYS;
                case "w" -> ChronoUnit.WEEKS;
                default -> null;
            };
            if (unit != null) {
                try {
                    return ZonedDateTime.now(zone).plus(sign * amount, unit);
                } catch (DateTimeException | ArithmeticException e) {
                    return null;
                }
            }
        }
        try {
            return ZonedDateTime.parse(trimmed);
        } catch (DateTimeParseException ignored) {
            // try LocalDateTime
        }
        try {
            return LocalDateTime.parse(trimmed).atZone(zone);
        } catch (DateTimeParseException ignored) {
            // try LocalDate
        }
        try {
            return LocalDate.parse(trimmed).atStartOfDay(zone);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    static String formatState(String stateStr) {
        StringBuilder sb = new StringBuilder(Math.min(stateStr.length(), MAX_STATE_DISPLAY_LENGTH + 8));
        boolean truncated = false;
        for (int i = 0; i < stateStr.length(); i++) {
            char c = stateStr.charAt(i);
            String escaped;
            if (c == '\n') {
                escaped = "\\n";
            } else if (c == '\r') {
                escaped = "\\r";
            } else if (c == '\t') {
                escaped = "\\t";
            } else if (Character.isISOControl(c)) {
                escaped = String.format("\\u%04X", (int) c);
            } else {
                escaped = null;
            }
            int tokenLen = escaped != null ? escaped.length() : 1;
            if (sb.length() + tokenLen > MAX_STATE_DISPLAY_LENGTH) {
                truncated = true;
                break;
            }
            if (escaped != null) {
                sb.append(escaped);
            } else {
                sb.append(c);
            }
        }
        if (truncated) {
            sb.append("... (").append(stateStr.length()).append(" chars)");
        }
        return sb.toString();
    }

    private static String formatDate(@Nullable Date date, ZoneId zone) {
        if (date == null) {
            return "-";
        }
        Instant instant = date.toInstant();
        return OUTPUT_TIMESTAMP_FORMAT.format(instant.atZone(zone));
    }

    @Override
    public List<String> getUsages() {
        return List.of(buildCommandUsage(CMD_SERVICES, "list registered persistence services"),
                buildCommandUsage(CMD_ITEMS + " [<serviceId>|default]", "list persisted items from a service"),
                buildCommandUsage(CMD_QUERY
                        + " <serviceId|default> <itemName> [--from <time>] [--to <time>] [--limit <n>] [--page <p>] [--order asc|desc] [--alias <alias>]",
                        "query historic states for an item"));
    }

    @Override
    public @Nullable ConsoleCommandCompleter getCompleter() {
        return this;
    }

    @Override
    public boolean complete(String[] args, int cursorArgumentIndex, int cursorPosition, List<String> candidates) {
        if (cursorArgumentIndex <= 0) {
            return SUBCMD_COMPLETER.complete(args, cursorArgumentIndex, cursorPosition, candidates);
        }
        String subCmd = args[0].toLowerCase(Locale.ROOT);
        if (cursorArgumentIndex == 1 && (CMD_ITEMS.equals(subCmd) || CMD_QUERY.equals(subCmd))) {
            List<String> serviceIds = new ArrayList<>();
            serviceIds.add(DEFAULT_SERVICE_TOKEN);
            for (PersistenceService service : persistenceServiceRegistry.getAll()) {
                if (service instanceof QueryablePersistenceService) {
                    serviceIds.add(service.getId());
                }
            }
            return new StringsCompleter(serviceIds, true).complete(args, cursorArgumentIndex, cursorPosition,
                    candidates);
        }
        if (CMD_QUERY.equals(subCmd)) {
            if (cursorArgumentIndex == 2) {
                List<String> itemNames = itemRegistry.getItems().stream().map(Item::getName).sorted().toList();
                return new StringsCompleter(itemNames, true).complete(args, cursorArgumentIndex, cursorPosition,
                        candidates);
            }
            if (cursorArgumentIndex >= 3) {
                String prev = args[cursorArgumentIndex - 1];
                if (OPT_ORDER.equals(prev) || OPT_ORDER_SHORT.equals(prev)) {
                    return ORDER_COMPLETER.complete(args, cursorArgumentIndex, cursorPosition, candidates);
                }
                if (OPT_FROM.equals(prev) || OPT_FROM_SHORT.equals(prev) || OPT_TO.equals(prev)
                        || OPT_TO_SHORT.equals(prev)) {
                    return TIME_COMPLETER.complete(args, cursorArgumentIndex, cursorPosition, candidates);
                }
                if (OPT_LIMIT.equals(prev) || OPT_LIMIT_SHORT.equals(prev) || OPT_PAGE.equals(prev)
                        || OPT_PAGE_SHORT.equals(prev) || OPT_ALIAS.equals(prev) || OPT_ALIAS_SHORT.equals(prev)) {
                    return false;
                }
                return OPTION_COMPLETER.complete(args, cursorArgumentIndex, cursorPosition, candidates);
            }
        }
        return false;
    }
}
