// Where the user stands in each of their competitions, for the Competitions
// tab's rows (this week) and the sheets notifications open: the daily standings
// (this week) and the Monday recap (last week). The list endpoint only has
// names, so this loads each competition's members and week and ranks them the
// way its Weekly page does.

import { useEffect, useState } from "react"
import {
    type CompetitionSummary,
    getCompetition,
    getCompetitionWeek,
    useApi
} from "@shared/index"
import type { Scheme } from "../../theme"
import { buildColorMap } from "./colors"
import { computeStandings, type MemberStanding } from "./standings"

/** Competitions ranked per load; each costs two requests. */
const MAX_COMPETITIONS = 10

export type CompetitionRank = {
    /** The user's place this week, 1 = first; null while no shared goal ranks anyone. */
    rank: number | null
    members: number
    /** Everyone, leader first; empty while no shared goal ranks anyone. */
    standings: MemberStanding[]
}

/** "1st", "2nd", "3rd", "11th". */
export function ordinal(n: number): string {
    const tens = n % 100
    if (tens >= 11 && tens <= 13) return `${n}th`
    return `${n}${["th", "st", "nd", "rd"][n % 10] ?? "th"}`
}

/**
 * Each competition's {@link CompetitionRank} by id, filled in as they load, for
 * the week [offset] weeks back (0 = this week, ranked by pace; earlier weeks by
 * goals met). Members are in their colors for [scheme].
 */
export function useCompetitionRanks(
    competitions: CompetitionSummary[],
    meID: string | undefined,
    offset = 0,
    scheme: Scheme = "light"
): Record<string, CompetitionRank> {
    const api = useApi()
    const [ranks, setRanks] = useState<Record<string, CompetitionRank>>({})

    useEffect(() => {
        let cancelled = false
        for (const { id } of competitions.slice(0, MAX_COMPETITIONS)) {
            Promise.all([
                getCompetition(api, id),
                getCompetitionWeek(api, id, offset)
            ])
                .then(([detail, week]) => {
                    if (cancelled) return
                    const standings =
                        week.goals.length > 0
                            ? computeStandings(
                                  detail,
                                  week,
                                  offset === 0,
                                  buildColorMap(detail.members, scheme)
                              )
                            : []
                    const place = standings.findIndex((s) => s.userID === meID)
                    setRanks((known) => ({
                        ...known,
                        [id]: {
                            rank: place >= 0 ? place + 1 : null,
                            members: detail.members.length,
                            standings
                        }
                    }))
                })
                .catch(() => {
                    // The row just goes without its standing.
                })
        }
        return () => {
            cancelled = true
        }
    }, [api, competitions, meID, offset, scheme])

    return ranks
}
