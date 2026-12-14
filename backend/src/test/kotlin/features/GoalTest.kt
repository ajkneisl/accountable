package com.accountable.features

import features.goals.GoalPeriod
import features.goals.GoalRevisions
import features.goals.Goals
import features.goals.createGoal
import features.goals.dayMask
import features.goals.goalsFor
import features.goals.reorderGoals
import features.goals.daysIn
import features.goals.deleteGoal
import features.goals.definitionAt
import features.goals.goalFor
import features.goals.goalRevisionsFor
import features.goals.weekWindow
import features.goals.updateGoal
import features.goals.upsertGoal
import features.habits.HabitColor
import integrations.WorkoutType
import api.Error
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.deleteAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import user.Users
import user.createUser

class GoalTest {
    @BeforeTest
    fun setup() {
        Database.connect(
            url = "jdbc:h2:mem:goal-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE",
            driver = "org.h2.Driver",
            user = "sa",
            password = "",
        )
        transaction {
            SchemaUtils.create(Users, Goals, GoalRevisions)
            GoalRevisions.deleteAll()
            Goals.deleteAll()
            Users.deleteAll()
        }
    }

    private fun newUser(): UUID =
        createUser("u${UUID.randomUUID().toString().take(8)}", "${UUID.randomUUID()}@e.com", "hash", "UTC").id

    @Test
    fun `required days default to every day and can be narrowed`() = runBlocking {
        val user = newUser()
        val created = upsertGoal(user, "github", "commits", GoalPeriod.DAILY, 1)
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6), daysIn(created.requiredDays))

        val mwf = listOf(0, 2, 4)
        assertTrue(updateGoal(user, "github", "commits", GoalPeriod.DAILY, null, null, requiredDays = dayMask(mwf)))
        assertEquals(mwf, daysIn(goalFor(user, "github", "commits", GoalPeriod.DAILY)!!.requiredDays))

        // Editing something else leaves them alone.
        updateGoal(user, "github", "commits", GoalPeriod.DAILY, 5, null)
        assertEquals(mwf, daysIn(goalFor(user, "github", "commits", GoalPeriod.DAILY)!!.requiredDays))
    }

    @Test
    fun `new goals have no color`() = runBlocking {
        val goal = upsertGoal(newUser(), "github", "commits", GoalPeriod.DAILY, 1)
        assertNull(goal.color)
    }

    @Test
    fun `update changes only the given fields`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "github", "commits", GoalPeriod.DAILY, 1)

        assertTrue(updateGoal(user, "github", "commits", GoalPeriod.DAILY, null, HabitColor.PLUM))
        var goal = goalFor(user, "github", "commits", GoalPeriod.DAILY)!!
        assertEquals(1L, goal.target)
        assertEquals(HabitColor.PLUM, goal.color)

        assertTrue(updateGoal(user, "github", "commits", GoalPeriod.DAILY, 3, null))
        goal = goalFor(user, "github", "commits", GoalPeriod.DAILY)!!
        assertEquals(3L, goal.target)
        assertEquals(HabitColor.PLUM, goal.color)
    }

    @Test
    fun `replacing a goal keeps its color`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "github", "commits", GoalPeriod.WEEKLY, 5)
        updateGoal(user, "github", "commits", GoalPeriod.WEEKLY, null, HabitColor.TEAL)

        val replaced = upsertGoal(user, "github", "commits", GoalPeriod.WEEKLY, 9)
        assertEquals(9L, replaced.target)
        assertEquals(HabitColor.TEAL, replaced.color)
    }

    @Test
    fun `replacing a goal keeps when it was created`() = runBlocking {
        val user = newUser()
        val created = upsertGoal(user, "github", "commits", GoalPeriod.WEEKLY, 5)
        Thread.sleep(5)

        val replaced = upsertGoal(user, "github", "commits", GoalPeriod.WEEKLY, 9)
        assertEquals(created.createdAt, replaced.createdAt)
    }

    @Test
    fun `update and delete only touch the owner's goal`() = runBlocking {
        val owner = newUser()
        val other = newUser()
        upsertGoal(owner, "github", "commits", GoalPeriod.DAILY, 1)

        assertFalse(updateGoal(other, "github", "commits", GoalPeriod.DAILY, 2, null))
        assertFalse(deleteGoal(other, "github", "commits", GoalPeriod.DAILY))
        assertFalse(updateGoal(owner, "github", "commits", GoalPeriod.WEEKLY, 2, null))

        assertTrue(deleteGoal(owner, "github", "commits", GoalPeriod.DAILY))
        assertNull(goalFor(owner, "github", "commits", GoalPeriod.DAILY))
    }

    @Test
    fun `update sets and removes a minimum workout length`() = runBlocking {
        val user = createUser("min", "min@e.com", "hash", "UTC").id
        upsertGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 3)

        updateGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, null, null, 30)
        assertEquals(30L, goalFor(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY)?.minWorkoutMin)

        // Editing something else leaves it alone.
        updateGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 4, null)
        assertEquals(30L, goalFor(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY)?.minWorkoutMin)

        updateGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, null, null, 0)
        assertNull(goalFor(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY)?.minWorkoutMin)
    }

    @Test
    fun `workout types are stored, edited and cleared`() = runBlocking {
        val user = createUser("types", "types@e.com", "hash", "UTC").id
        val lifting = setOf(WorkoutType.WEIGHTLIFTING)
        upsertGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 3, workoutTypes = lifting)
        suspend fun stored() = goalFor(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY)?.workoutTypes
        assertEquals(lifting, stored())

        // Editing something else leaves them alone.
        updateGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 4, null)
        assertEquals(lifting, stored())

        val strength = setOf(WorkoutType.WEIGHTLIFTING, WorkoutType.CORE)
        updateGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, null, null, workoutTypes = strength)
        assertEquals(strength, stored())

        // Empty counts every type again, and so does naming every type.
        updateGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, null, null, workoutTypes = emptySet())
        assertNull(stored())
        updateGoal(
            user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, null, null,
            workoutTypes = WorkoutType.entries.toSet(),
        )
        assertNull(stored())
    }

    /** Move [userID]'s goals back a month, so they predate the current week. */
    private fun backdate(userID: UUID) = transaction {
        Goals.update({ Goals.userID eq userID }) {
            it[createdAt] = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
        }
    }

    @Test
    fun `an edit keeps the goal as it was for earlier weeks`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "github", "commits", GoalPeriod.DAILY, 1)
        backdate(user)
        val weekStart = weekWindow(System.currentTimeMillis(), java.time.ZoneOffset.UTC, 0).first

        updateGoal(user, "github", "commits", GoalPeriod.DAILY, 3, null, requiredDays = dayMask(listOf(0)))
        // A second edit the same week doesn't replace what last week was held to.
        updateGoal(user, "github", "commits", GoalPeriod.DAILY, 5, null)

        val revision = goalRevisionsFor(user).single()
        assertEquals(1, revision.target)
        assertEquals(daysIn(0b1111111), daysIn(revision.requiredDays))
        assertEquals(weekStart, revision.validUntil)

        val goal = goalFor(user, "github", "commits", GoalPeriod.DAILY)!!
        val revisions = goalRevisionsFor(user)
        assertEquals(1, goal.definitionAt(revisions, weekStart - 1).target)
        assertEquals(5, goal.definitionAt(revisions, weekStart).target)

        // Recreating the goal starts it fresh.
        assertTrue(deleteGoal(user, "github", "commits", GoalPeriod.DAILY))
        assertTrue(goalRevisionsFor(user).isEmpty())
    }

    @Test
    fun `no revision is kept for a color change or a goal made this week`() = runBlocking {
        val user = newUser()
        upsertGoal(user, "github", "commits", GoalPeriod.DAILY, 1)
        updateGoal(user, "github", "commits", GoalPeriod.DAILY, 4, null)
        upsertGoal(user, "github", "commits", GoalPeriod.WEEKLY, 5)
        backdate(user)
        updateGoal(user, "github", "commits", GoalPeriod.WEEKLY, null, HabitColor.PLUM)
        upsertGoal(user, "github", "commits", GoalPeriod.WEEKLY, 5)
        assertTrue(goalRevisionsFor(user).isEmpty())

        // Replacing an older goal through create counts as an edit.
        upsertGoal(user, "github", "commits", GoalPeriod.WEEKLY, 8)
        assertEquals(5, goalRevisionsFor(user).single().target)
    }

    @Test
    fun `a user can have several goals on one metric`() = runBlocking {
        val user = newUser()
        val lifting =
            createGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 4, 30, workoutTypes = setOf(WorkoutType.WEIGHTLIFTING))
        val cardio =
            createGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 2, 30, workoutTypes = setOf(WorkoutType.RUN, WorkoutType.WALK))
        assertEquals(setOf(lifting.id, cardio.id), goalsFor(user).map { it.id }.toSet())

        // Each is changed and removed on its own.
        assertTrue(updateGoal(user, cardio.id, 3, HabitColor.PLUM))
        assertEquals(4, goalFor(user, lifting.id)!!.target)
        assertNull(goalFor(user, lifting.id)!!.color)
        assertEquals(3, goalFor(user, cardio.id)!!.target)

        // An older app names a goal by its metric, which no longer says which one it means.
        assertEquals(409, assertFailsWith<Error> { goalFor(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY) }.statusCode)
        assertEquals(
            409,
            assertFailsWith<Error> { upsertGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 5) }.statusCode,
        )

        assertTrue(deleteGoal(user, lifting.id))
        assertEquals(listOf(cardio.id), goalsFor(user).map { it.id })
        // With one left, the old way finds it again.
        assertEquals(cardio.id, goalFor(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY)!!.id)
    }

    @Test
    fun `a goal can't be changed or removed by its ID from another account`() = runBlocking {
        val owner = newUser()
        val goal = createGoal(owner, "github", "commits", GoalPeriod.DAILY, 1)
        val other = newUser()
        assertFalse(updateGoal(other, goal.id, 2, null))
        assertFalse(deleteGoal(other, goal.id))
        assertNull(goalFor(other, goal.id))
        assertEquals(1, goalFor(owner, goal.id)!!.target)
    }

    @Test
    fun `a goal can be named, renamed and unnamed`() = runBlocking {
        val user = newUser()
        val goal = createGoal(user, "apple_fitness", "workouts", GoalPeriod.WEEKLY, 4, name = "  Lifting  ")
        assertEquals("Lifting", goal.name)

        // Renaming leaves everything else, and isn't an edit earlier weeks need to remember.
        assertTrue(updateGoal(user, goal.id, null, null, name = "Gym"))
        val renamed = goalFor(user, goal.id)!!
        assertEquals("Gym", renamed.name)
        assertEquals(4, renamed.target)
        assertTrue(goalRevisionsFor(user).isEmpty())

        // Blank goes back to no name; left out, it's kept.
        updateGoal(user, goal.id, 5, null)
        assertEquals("Gym", goalFor(user, goal.id)!!.name)
        updateGoal(user, goal.id, null, null, name = " ")
        assertNull(goalFor(user, goal.id)!!.name)

        val tooLong = assertFailsWith<Error> { updateGoal(user, goal.id, null, null, name = "x".repeat(41)) }
        assertEquals(400, tooLong.statusCode)
    }

    @Test
    fun `goals keep the order they're put in, with new ones on top`() = runBlocking {
        val user = newUser()
        val a = createGoal(user, "github", "commits", GoalPeriod.DAILY, 1)
        Thread.sleep(5)
        val b = createGoal(user, "apple_steps", "steps", GoalPeriod.DAILY, 1_000)
        assertEquals(listOf(b.id, a.id), goalsFor(user).map { it.id })

        assertTrue(reorderGoals(user, listOf(a.id, b.id)))
        assertEquals(listOf(a.id, b.id), goalsFor(user).map { it.id })

        val c = createGoal(user, "chess_com", "games", GoalPeriod.WEEKLY, 3)
        assertEquals(listOf(c.id, a.id, b.id), goalsFor(user).map { it.id })

        // It has to be every goal, once, and only the user's own.
        assertFalse(reorderGoals(user, listOf(a.id, b.id)))
        assertFalse(reorderGoals(user, listOf(a.id, a.id, b.id)))
        val other = createGoal(newUser(), "github", "commits", GoalPeriod.DAILY, 1)
        assertFalse(reorderGoals(user, listOf(c.id, a.id, other.id)))
        assertEquals(listOf(c.id, a.id, b.id), goalsFor(user).map { it.id })
    }
}
