package api

/** Where the website is, for links in emails: `WEB_URL`, or production's. */
val webUrl: String = (System.getenv("WEB_URL") ?: "https://beacc.app").trimEnd('/')
