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
package org.openhab.core.persistence;

import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.items.Item;
import org.openhab.core.types.State;
import org.openhab.core.types.TimeSeries;

/**
 * This class provides an interface to the a {@link PersistenceService} to allow data to be stored
 * at a specific time. This allows bindings that interface to devices that store data internally,
 * and then periodically provide it to the server to be accommodated.
 *
 * @author Chris Jackson - Initial contribution
 * @author Mark Herwege - Implement aliases
 * @author Bernd Weymann - Add bulk store for time series
 */
@NonNullByDefault
public interface ModifiablePersistenceService extends QueryablePersistenceService {
    /**
     * <p>
     * Stores the historic item value. This allows the item, time and value to be specified.
     *
     * <p>
     * Adding data with the same time as an existing record should update the current record value rather than adding a
     * new record.
     *
     * <p>
     * Implementors should keep in mind that all registered {@link PersistenceService}s are called synchronously. Hence
     * long running operations should be processed asynchronously. E.g. <code>store</code> adds things to a queue which
     * is processed by some asynchronous workers (Quartz Job, Thread, etc.).
     *
     * @param item the data to be stored
     * @param date the date of the record
     * @param state the state to be recorded
     */
    void store(Item item, ZonedDateTime date, State state);

    /**
     * <p>
     * Stores the historic item value under a specified alias. This allows the item, time and value to be specified.
     *
     * <p>
     * Adding data with the same time as an existing record should update the current record value rather than adding a
     * new record.
     *
     * <p>
     * Implementors should keep in mind that all registered {@link PersistenceService}s are called synchronously. Hence
     * long running operations should be processed asynchronously. E.g. <code>store</code> adds things to a queue which
     * is processed by some asynchronous workers (Quartz Job, Thread, etc.).
     *
     * @param item the data to be stored
     * @param date the date of the record
     * @param state the state to be recorded
     */
    void store(Item item, ZonedDateTime date, State state, @Nullable String alias);

    /**
     * Stores all entries of a {@link TimeSeries} for an item in one call.
     * <p>
     * The {@link TimeSeries#getPolicy() policy} of the time series defines how the entries are added:
     * <ul>
     * <li>{@link TimeSeries.Policy#ADD}: the entries are added to the already persisted data.</li>
     * <li>{@link TimeSeries.Policy#REPLACE}: all persisted data of the item between {@link TimeSeries#getBegin()} and
     * {@link TimeSeries#getEnd()} is removed first, the entries are added afterwards.</li>
     * </ul>
     * <p>
     * The default implementation reproduces the behavior the persistence manager applied before this method existed:
     * the range is removed by calling {@link #remove(FilterCriteria, String)} once if the policy is
     * {@link TimeSeries.Policy#REPLACE}, and every entry is stored by calling
     * {@link #store(Item, ZonedDateTime, State, String)} afterwards. The timestamps are converted from
     * {@link java.time.Instant} to {@link ZonedDateTime} using the system default time zone.
     * <p>
     * An empty time series must be ignored, it contains no timestamps and therefore does not define a range that could
     * be replaced.
     * <p>
     * Implementations that are able to store multiple entries more efficiently are encouraged to override this method.
     * An overriding implementation is responsible for applying the policy itself, in particular it must remove the
     * range for {@link TimeSeries.Policy#REPLACE}, otherwise stale entries remain persisted. Removing the range and
     * storing the entries is not required to be atomic; a failure while storing can leave the time series partially
     * persisted.
     * <p>
     * Implementors should keep in mind that all registered {@link PersistenceService}s are called synchronously. Hence
     * long running operations should be processed asynchronously. E.g. <code>store</code> adds things to a queue which
     * is processed by some asynchronous workers (Quartz Job, Thread, etc.).
     * <p>
     * An implementation that processes the entries asynchronously must copy them before returning, as the caller keeps
     * ownership of the passed {@link TimeSeries} instance and may modify it.
     * <p>
     * For {@link TimeSeries.Policy#REPLACE}, an implementation that processes the entries asynchronously must still
     * remove the range before this method returns, so that a query never returns replaced entries after the call. Only
     * storing the new entries may be deferred. Callers must therefore not rely on a query right after this method
     * returns to include the new entries. As such queries are used to restore the item state and to schedule the next
     * forecast, implementations should make the entries available to queries before returning whenever possible.
     *
     * @param item the item the time series belongs to
     * @param timeSeries the {@link TimeSeries} to store
     * @param alias the alias under which the item should be persisted, may be null
     * @since 5.4.0
     */
    default void store(Item item, TimeSeries timeSeries, @Nullable String alias) {
        if (timeSeries.size() == 0) {
            return;
        }
        ZoneId timeZone = ZoneId.systemDefault();
        if (timeSeries.getPolicy() == TimeSeries.Policy.REPLACE) {
            FilterCriteria filter = new FilterCriteria().setItemName(item.getName())
                    .setBeginDate(timeSeries.getBegin().atZone(timeZone))
                    .setEndDate(timeSeries.getEnd().atZone(timeZone));
            remove(filter, alias);
        }
        timeSeries.getStates().forEach(entry -> store(item, entry.timestamp().atZone(timeZone), entry.state(), alias));
    }

    /**
     * Removes data associated with an item from a persistence service.
     * If all data is removed for the specified item, the persistence service should free any resources associated with
     * the item (e.g. remove any tables or delete files from the storage).
     * If the persistence service implementing this method supports aliases for item names, the default implementation
     * of {@link #remove(FilterCriteria, String)} should be overriden as well.
     *
     * @param filter the filter to apply to the data removal. ItemName can not be null.
     * @return true if the query executed successfully
     * @throws IllegalArgumentException if item name is null.
     */
    boolean remove(FilterCriteria filter) throws IllegalArgumentException;

    /**
     * Removes data associated with an item from a persistence service.
     * If all data is removed for the specified item, the persistence service should free any resources associated with
     * the item (e.g. remove any tables or delete files from the storage).
     * Persistence services supporting aliases, and relying on lookups in the item registry, should override the default
     * implementation from this interface.
     *
     * @param filter the filter to apply to the data removal. ItemName can not be null.
     * @param alias for item name in database
     * @return true if the query executed successfully
     * @throws IllegalArgumentException if item name is null.
     */
    default boolean remove(FilterCriteria filter, @Nullable String alias) throws IllegalArgumentException {
        // Default implementation changes the filter to have the alias as itemName.
        // This gives correct results as long as the persistence service does not rely on a lookup in the item registry
        // (in which case the item will not be found).
        if (alias != null) {
            FilterCriteria aliasFilter = new FilterCriteria(filter).setItemName(alias);
            return remove(aliasFilter);
        }
        return remove(filter);
    }
}
