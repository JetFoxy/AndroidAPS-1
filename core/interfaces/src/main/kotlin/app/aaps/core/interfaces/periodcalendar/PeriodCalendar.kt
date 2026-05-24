package app.aaps.core.interfaces.periodcalendar

interface PeriodCalendar {

    /** Returns the formatted cycle day string (e.g. "01ME", "15", "--") or empty if plugin not set up. */
    fun getCycleDayText(): String = "--"
}
