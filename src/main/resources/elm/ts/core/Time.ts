// Elm's `Time`.
//
// A `Zone` is an offset in minutes plus a list of eras, as in elm/time. `Time.here` reports the
// browser's *current* offset, which is what elm/time does too — it is not a full IANA zone, so a
// timestamp from the other side of a daylight-saving boundary is converted with today's offset.

import { c0, c1, List, list, Sub, toArray } from "./Kernel";
import { task, Task } from "./Task";

export type Posix = { $: "Posix"; _: [number] };

export type Era = { start: number; offset: number };

export type Zone = { $: "Zone"; _: [number, List<Era>] };

export type Month =
  | { $: "Jan"; _: [] } | { $: "Feb"; _: [] } | { $: "Mar"; _: [] } | { $: "Apr"; _: [] }
  | { $: "May"; _: [] } | { $: "Jun"; _: [] } | { $: "Jul"; _: [] } | { $: "Aug"; _: [] }
  | { $: "Sep"; _: [] } | { $: "Oct"; _: [] } | { $: "Nov"; _: [] } | { $: "Dec"; _: [] };

export type Weekday =
  | { $: "Mon"; _: [] } | { $: "Tue"; _: [] } | { $: "Wed"; _: [] } | { $: "Thu"; _: [] }
  | { $: "Fri"; _: [] } | { $: "Sat"; _: [] } | { $: "Sun"; _: [] };

export type ZoneName = { $: "Name"; _: [string] } | { $: "Offset"; _: [number] };

const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
const WEEKDAYS = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];

export function millisToPosix(millis: number): Posix {
  return { $: "Posix", _: [millis] };
}

export function posixToMillis(t: Posix): number {
  return t._[0];
}

export const utc: Zone = { $: "Zone", _: [0, list([])] };

export function customZone(offset: number): (eras: List<Era>) => Zone {
  return (eras) => ({ $: "Zone", _: [offset, eras] });
}

/** The offset in minutes this zone applies to that instant, consulting its eras first. */
function offsetOf(zone: Zone, t: Posix): number {
  const minutes = Math.floor(t._[0] / 60000);
  for (const era of toArray(zone._[1])) {
    if (minutes > era.start) {
      return era.offset;
    }
  }
  return zone._[0];
}

/** The instant shifted into the zone, so the UTC accessors below read off local values. */
function shifted(zone: Zone, t: Posix): Date {
  return new Date(t._[0] + offsetOf(zone, t) * 60000);
}

export function toYear(zone: Zone): (t: Posix) => number {
  return (t) => shifted(zone, t).getUTCFullYear();
}

export function toMonth(zone: Zone): (t: Posix) => Month {
  return (t) => c0(MONTHS[shifted(zone, t).getUTCMonth()]) as Month;
}

export function toDay(zone: Zone): (t: Posix) => number {
  return (t) => shifted(zone, t).getUTCDate();
}

export function toWeekday(zone: Zone): (t: Posix) => Weekday {
  return (t) => c0(WEEKDAYS[shifted(zone, t).getUTCDay()]) as Weekday;
}

export function toHour(zone: Zone): (t: Posix) => number {
  return (t) => shifted(zone, t).getUTCHours();
}

export function toMinute(zone: Zone): (t: Posix) => number {
  return (t) => shifted(zone, t).getUTCMinutes();
}

export function toSecond(zone: Zone): (t: Posix) => number {
  return (t) => shifted(zone, t).getUTCSeconds();
}

export function toMillis(zone: Zone): (t: Posix) => number {
  return (t) => shifted(zone, t).getUTCMilliseconds();
}

// `Time.now` is a value in Elm, not a function — the task is built once and reads the clock when
// the runtime runs it, not when this module is loaded.
export const now: Task<never, Posix> = task<never, Posix>(async () => c1("Ok", millisToPosix(Date.now())));

export const here: Task<never, Zone> = task<never, Zone>(async () =>
  // getTimezoneOffset is minutes *behind* UTC, the opposite sign from Elm's zone offset.
  c1("Ok", { $: "Zone", _: [-new Date().getTimezoneOffset(), list([])] } as Zone),
);

export const getZoneName: Task<never, ZoneName> = task<never, ZoneName>(async () => {
  try {
    const name = Intl.DateTimeFormat().resolvedOptions().timeZone;
    return c1("Ok", { $: "Name", _: [name] } as ZoneName);
  } catch {
    return c1("Ok", { $: "Offset", _: [-new Date().getTimezoneOffset()] } as ZoneName);
  }
});

export function every(millis: number): <msg>(toMsg: (t: Posix) => msg) => Sub<msg> {
  return <msg>(toMsg: (t: Posix) => msg): Sub<msg> => ({
    $: "Sub",
    subs: [
      {
        key: "Time.every:" + millis,
        start: (dispatch) => {
          const id = setInterval(() => dispatch(toMsg(millisToPosix(Date.now()))), millis);
          return () => clearInterval(id);
        },
      },
    ],
  });
}
