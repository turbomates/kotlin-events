package com.turbomates.event.exposed

import com.turbomates.event.EventStore
import org.jetbrains.exposed.v1.core.Key
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.statements.GlobalStatementInterceptor
import org.jetbrains.exposed.v1.core.transactions.transactionScope
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction

/**
 * Writes the events raised in a transaction to the outbox of [outbox], in the same transaction as the
 * business data. Register it with [Outbox.install], it is not picked up by a service loader: it needs
 * the bucket count and the serialization the application is running with.
 *
 * A nested transaction is a savepoint on the connection of the outer one. With [OutboxConnections] its
 * commit defers the events, and the commit of the outermost transaction writes all of them at once.
 */
class OutboxInterceptor(internal val outbox: Outbox) : GlobalStatementInterceptor {

    override fun beforeCommit(transaction: Transaction) {
        val raised = transaction.events.raiseEvents().toList().map {
            PublicEvent(it, traceInformation = outbox.traceInformation())
        }
        if (transaction is JdbcTransaction && transaction.outerTransaction != null) {
            outbox.batchEventsInsert(raised)
        } else {
            val deferred = if (transaction is JdbcTransaction && transaction.hasDeferred) {
                (transaction.connection as? OutboxConnection<*>)?.drain().orEmpty()
            } else {
                emptyList()
            }
            outbox.write(deferred + raised, history = raised)
        }
    }
}

/** Whether the connection of an outermost transaction holds deferred events: asking for `connection` opens one. */
internal var Transaction.hasDeferred: Boolean
    get() = getUserData(HAS_DEFERRED) ?: false
    set(value) {
        if (value) putUserData(HAS_DEFERRED, true)
    }

private val HAS_DEFERRED = Key<Boolean>()

val Transaction.events: EventStore by transactionScope { getOrCreate(Key()) { EventStore() } }
