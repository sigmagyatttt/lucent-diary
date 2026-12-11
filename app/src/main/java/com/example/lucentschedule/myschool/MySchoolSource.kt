package com.example.lucentschedule.myschool

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

interface MySchoolSource {
    fun profile(): JSONObject
    fun schedule(profile: JSONObject, from: LocalDate, to: LocalDate): JSONArray
    fun homework(profile: JSONObject, from: LocalDate, to: LocalDate): JSONArray
    fun marks(profile: JSONObject): JSONArray

    companion object {
        fun of(store: MySchoolStore): MySchoolSource {
            val region = store.region()
            return if (region.isEpgu) {
                MySchoolEpguClient(store, region)
            } else {
                MySchoolMesClient(store, region)
            }
        }
    }
}
