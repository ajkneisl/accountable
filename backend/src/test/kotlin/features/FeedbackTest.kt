package com.accountable.features

import api.Error
import features.feedback.Feedback
import features.feedback.FeedbackKind
import features.feedback.MAX_FEEDBACK
import features.feedback.SendFeedbackRequest
import features.feedback.archiveFeedback
import features.feedback.listFeedback
import features.feedback.sendFeedback
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.deleteAll
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import user.Users
import user.createUser
import user.findUserByID

class FeedbackTest {
    @BeforeTest
    fun setup() {
        Database.connect(
            url = "jdbc:h2:mem:feedback-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
            driver = "org.h2.Driver",
            user = "sa",
            password = "",
        )
        transaction {
            SchemaUtils.create(Users, Feedback)
            Feedback.deleteAll()
            Users.deleteAll()
        }
    }

    private fun newUser(): UUID =
        createUser("u${UUID.randomUUID().toString().take(8)}", "${UUID.randomUUID()}@e.com", "hash", "UTC").id

    @Test
    fun `feedback is stored tidied, listed for admins, and archived`() = runBlocking<Unit> {
        val user = newUser()
        val admin = newUser()
        sendFeedback(user, SendFeedbackRequest(FeedbackKind.BUG, "  It crashes\r\nwhen I sync  ", " 1.5.0 (55) ", "iOS"))

        val open = listFeedback(archived = false).single()
        assertEquals(FeedbackKind.BUG, open.kind)
        assertEquals("It crashes\nwhen I sync", open.message)
        assertEquals("1.5.0 (55)", open.appVersion)
        assertEquals("ios", open.platform)
        assertEquals(user.toString(), open.from.userID)

        archiveFeedback(UUID.fromString(open.id), admin, archived = true)
        assertTrue(listFeedback(archived = false).isEmpty())
        val archived = listFeedback(archived = true).single()
        assertEquals(findUserByID(admin)!!.username, archived.archivedBy)

        archiveFeedback(UUID.fromString(open.id), admin, archived = false)
        assertNull(listFeedback(archived = false).single().archivedAt)
        assertFailsWith<Error> { archiveFeedback(UUID.randomUUID(), admin, archived = true) }
    }

    @Test
    fun `empty, overlong and too frequent feedback is refused`() = runBlocking<Unit> {
        val user = newUser()
        assertFailsWith<Error> { sendFeedback(user, SendFeedbackRequest(FeedbackKind.IDEA, "   ")) }
        assertFailsWith<Error> {
            sendFeedback(user, SendFeedbackRequest(FeedbackKind.IDEA, "a".repeat(MAX_FEEDBACK + 1)))
        }
        repeat(5) { sendFeedback(user, SendFeedbackRequest(FeedbackKind.IDEA, "idea $it")) }
        val error = assertFailsWith<Error> { sendFeedback(user, SendFeedbackRequest(FeedbackKind.IDEA, "one more")) }
        assertEquals(429, error.statusCode)
        // Someone else isn't held back by it.
        sendFeedback(newUser(), SendFeedbackRequest(FeedbackKind.OTHER, "hi"))
    }

    @Test
    fun `feedback goes with the account`() = runBlocking<Unit> {
        val user = newUser()
        sendFeedback(user, SendFeedbackRequest(FeedbackKind.OTHER, "bye"))
        transaction { Users.deleteWhere { it.run { Users.id eq user } } }
        assertEquals(0L, transaction { Feedback.selectAll().count() })
    }
}
