package com.example.lucentschedule.myschool

enum class MySchoolRegion(
    val id: String,
    val title: String,
    val shortTitle: String,
    val apiBase: String,
    val siteUrl: String,
    val loginUrl: String,
    val isEpgu: Boolean,
    val isMoscow: Boolean,
    val regionCode: String,
    val cookieHosts: List<String>
) {
    GOSUSLUGI(
        id = "gosuslugi",
        title = "Госуслуги · Моя школа (все регионы)",
        shortTitle = "Госуслуги (РФ)",
        apiBase = "https://www.gosuslugi.ru",
        siteUrl = "https://www.gosuslugi.ru",
        loginUrl = "",
        isEpgu = true,
        isMoscow = false,
        regionCode = "",
        cookieHosts = emptyList()
    ),
    MOSREG(
        id = "mosreg",
        title = "Московская область (Моя школа)",
        shortTitle = "Московская обл.",
        apiBase = "https://authedu.mosreg.ru",
        siteUrl = "https://myschool.mosreg.ru/",
        loginUrl = "https://authedu.mosreg.ru/v3/auth/esia/login?redirect_url=dnevnik-myschool%3A%2F%2FauthRegionRedirect",
        isEpgu = false,
        isMoscow = false,
        regionCode = "50",
        cookieHosts = listOf(
            "https://authedu.mosreg.ru",
            "https://myschool.mosreg.ru",
            "https://mosreg.ru"
        )
    ),
    MOSCOW(
        id = "moscow",
        title = "Москва (МЭШ)",
        shortTitle = "Москва (МЭШ)",
        apiBase = "https://school.mos.ru",
        siteUrl = "https://school.mos.ru/",
        loginUrl = "https://school.mos.ru/",
        isEpgu = false,
        isMoscow = true,
        regionCode = "77",
        cookieHosts = listOf(
            "https://school.mos.ru",
            "https://dnevnik.mos.ru",
            "https://mos.ru"
        )
    );

    companion object {
        fun fromId(raw: String?): MySchoolRegion =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: GOSUSLUGI
    }
}
