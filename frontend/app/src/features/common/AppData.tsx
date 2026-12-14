// Shared authenticated-app state — the native counterpart of web's AppShell.
//
// On web the shell renders the sidebar and an <Outlet />, so the dashboard fetch
// survives navigation. Here the equivalent is a provider mounted above the tab
// navigator: the tabs swap underneath it, so goals/competitions/integrations are
// fetched once and shared, and the goal sheets can be opened from any tab.

import {
    createContext,
    useCallback,
    useContext,
    useEffect,
    useMemo,
    useRef,
    useState,
    type ReactNode
} from "react"
import {
    type CompetitionDetail,
    type CompetitionSummary,
    type DayStatus,
    type StreakDay,
    type Goal,
    type GoalColor,
    type IntegrationStatus,
    type Workout,
    type WorkoutType,
    deleteGoal,
    getDashboard,
    reorderGoals,
    updateGoal,
    useApi
} from "@shared/index"
import { AddWorkoutSheet } from "../integration/components/AddWorkoutSheet"
import { EditGoalSheet } from "../dashboard/components/EditGoalSheet"
import {
    takesMinWorkout,
    takesWorkoutTypes
} from "../dashboard/components/workoutFilters"
import { NewGoalSheet } from "../dashboard/components/NewGoalSheet"
import { goalKey } from "../dashboard/types"

export interface DashboardData {
    goals: Goal[]
    /** Goals from the user's competitions, each tagged with its `competition`. */
    competitionGoals: Goal[]
    streak: number
    history: DayStatus[]
    /** {@link history} with the goals that decided each day. */
    historyDetail?: StreakDay[]
    competitions: CompetitionSummary[]
    topCompetition: CompetitionDetail | null
    workouts: Workout[]
    integrations: IntegrationStatus[]
}

const EMPTY: DashboardData = {
    goals: [],
    competitionGoals: [],
    streak: 0,
    history: [],
    competitions: [],
    topCompetition: null,
    workouts: [],
    integrations: []
}

interface AppData {
    data: DashboardData
    loading: boolean
    error: string | null
    /** Re-fetch all shared data (goals, competitions, integrations, workouts…). */
    reload: () => void
    /** Open the global "new goal" sheet from anywhere in the tab stack. */
    openNewGoal: () => void
    /** Open the edit sheet (target, color, delete) for the goal with [key] (see goalKey). */
    openEditGoal: (key: string) => void
    /** Open the "log a workout" sheet from anywhere in the tab stack. */
    openLogWorkout: () => void
    /**
     * Put the user's own goals in the order of [ids], which names each of them
     * once. It shows straight away; the new order is saved behind it.
     */
    setGoalOrder: (ids: string[]) => void
}

const AppDataContext = createContext<AppData | null>(null)

/** Access the shared dashboard data + actions provided by [AppDataProvider]. */
export function useAppData(): AppData {
    const ctx = useContext(AppDataContext)
    if (!ctx) {
        throw new Error("useAppData must be used within <AppDataProvider>")
    }
    return ctx
}

export function AppDataProvider({ children }: { children: ReactNode }) {
    const api = useApi()
    const [data, setData] = useState<DashboardData>(EMPTY)
    const [loading, setLoading] = useState(true)
    const [error, setError] = useState<string | null>(null)
    const [tick, setTick] = useState(0)
    const [newGoalOpen, setNewGoalOpen] = useState(false)
    const [editGoalKey, setEditGoalKey] = useState<string | null>(null)
    const [logWorkoutOpen, setLogWorkoutOpen] = useState(false)

    useEffect(() => {
        let cancelled = false
        setLoading(true)
        ;(async () => {
            try {
                // One request for the whole dashboard (see GET /api/dashboard).
                const d = await getDashboard(api)
                if (cancelled) return
                setData(d)
                // Cleared only now, so a retry keeps the error up until it works.
                setError(null)
            } catch (err) {
                if (cancelled) return
                setError(err instanceof Error ? err.message : "failed to load")
            } finally {
                if (!cancelled) setLoading(false)
            }
        })()
        return () => {
            cancelled = true
        }
    }, [api, tick])

    const reload = useCallback(() => setTick((n) => n + 1), [])
    const openNewGoal = useCallback(() => setNewGoalOpen(true), [])
    const openEditGoal = useCallback((key: string) => setEditGoalKey(key), [])
    const closeEditGoal = useCallback(() => setEditGoalKey(null), [])
    const openLogWorkout = useCallback(() => setLogWorkoutOpen(true), [])
    const editing =
        editGoalKey !== null
            ? data.goals.find((g) => goalKey(g) === editGoalKey)
            : undefined

    // Changes apply to the cached goals right away; the reload then catches up
    // the streak and history, which depend on every goal's target.
    const saveGoal = useCallback(
        async (
            goal: Goal,
            target: number,
            color: GoalColor,
            minWorkoutMin: number | null,
            requiredDays: number[],
            workoutTypes: WorkoutType[] | null,
            name: string,
            icon: WorkoutType | null
        ) => {
            const updated = await updateGoal(api, goal.id, {
                target,
                color,
                // Empty goes back to showing it by its target and metric.
                name,
                // 0 removes a minimum; other goals don't have one to change.
                ...(takesMinWorkout(goal.integration, goal.metric)
                    ? { minWorkoutMin: minWorkoutMin ?? 0 }
                    : {}),
                // Empty counts every type again, and picks the icon from them.
                ...(takesWorkoutTypes(goal.integration, goal.metric)
                    ? { workoutTypes: workoutTypes ?? [], icon: icon ?? "" }
                    : {}),
                ...(goal.period === "DAILY" ? { requiredDays } : {})
            })
            setData((prev) => ({
                ...prev,
                goals: prev.goals.map((g) =>
                    goalKey(g) === goalKey(goal) ? updated : g
                )
            }))
            reload()
        },
        [api, reload]
    )

    // Saves go one after another, so quick taps land in the order they were made.
    const savingOrder = useRef<Promise<void>>(Promise.resolve())
    const setGoalOrder = useCallback(
        (ids: string[]) => {
            setData((prev) => ({
                ...prev,
                goals: ids.flatMap((id) => {
                    const goal = prev.goals.find((g) => g.id === id)
                    return goal ? [goal] : []
                })
            }))
            savingOrder.current = savingOrder.current
                .then(() => reorderGoals(api, ids))
                // Out of step with the server: take its order back.
                .catch(reload)
        },
        [api, reload]
    )

    const removeGoal = useCallback(
        async (goal: Goal) => {
            await deleteGoal(api, goal.id)
            setData((prev) => ({
                ...prev,
                goals: prev.goals.filter((g) => goalKey(g) !== goalKey(goal))
            }))
            reload()
        },
        [api, reload]
    )

    const value = useMemo(
        () => ({
            data,
            loading,
            error,
            reload,
            openNewGoal,
            openEditGoal,
            openLogWorkout,
            setGoalOrder
        }),
        [
            data,
            loading,
            error,
            reload,
            openNewGoal,
            openEditGoal,
            openLogWorkout,
            setGoalOrder
        ]
    )

    return (
        <AppDataContext.Provider value={value}>
            {children}
            {newGoalOpen && (
                <NewGoalSheet
                    onClose={() => setNewGoalOpen(false)}
                    onCreated={reload}
                />
            )}
            {logWorkoutOpen && (
                <AddWorkoutSheet
                    onClose={() => setLogWorkoutOpen(false)}
                    onCreated={reload}
                />
            )}
            {editing && (
                <EditGoalSheet
                    key={goalKey(editing)}
                    goal={editing}
                    onClose={closeEditGoal}
                    onSave={(
                        target,
                        color,
                        minWorkoutMin,
                        requiredDays,
                        workoutTypes,
                        name,
                        icon
                    ) =>
                        saveGoal(
                            editing,
                            target,
                            color,
                            minWorkoutMin,
                            requiredDays,
                            workoutTypes,
                            name,
                            icon
                        )
                    }
                    onDelete={() => removeGoal(editing)}
                />
            )}
        </AppDataContext.Provider>
    )
}
