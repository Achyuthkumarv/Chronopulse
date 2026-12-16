import cronstrue from 'cronstrue'

/** A cron in plain words, or null when cronstrue can't read it. Handles Spring's 6-field form. */
export function describeCron(cron: string): string | null {
  try {
    return cronstrue.toString(cron.trim(), { use24HourTimeFormat: true, throwExceptionOnParseError: true, verbose: false })
  } catch {
    return null
  }
}
