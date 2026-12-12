package com.accountable.features

import features.goals.GoalPeriod
import features.goals.Goals
import features.goals.dayMask
import features.goals.daysIn
import features.goals.deleteGoal
import features.goals.goalFor
import features.goals.updateGoal
import features.goals.upsertGoal
import features.habits.HabitColor
import integrations.WorkoutType
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.deleteAll
import org.jetbrains.exposed.sql.transactions.transaction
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
            SchemaUtils.create(Users, Goals)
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
}
