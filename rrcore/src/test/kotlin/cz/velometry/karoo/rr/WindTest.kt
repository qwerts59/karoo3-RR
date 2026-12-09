package cz.velometry.karoo.rr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WindTest {
    @Test
    fun vitrVuciJizde() {
        // jedu na sever, fouká od severu = přímo do obličeje
        val head = RelativeWind.of(0.0, 20.0, 0.0)
        assertEquals(RelativeWind.Kind.HEAD, head.kind)
        assertEquals(20.0, head.headwind, 1e-9)
        // jedu na východ (90°), fouká od západu (270°) = do zad
        val tail = RelativeWind.of(270.0, 15.0, 90.0)
        assertEquals(RelativeWind.Kind.TAIL, tail.kind)
        assertEquals(-15.0, tail.headwind, 1e-9)
        // jedu na sever, fouká od východu = zprava
        val right = RelativeWind.of(90.0, 10.0, 0.0)
        assertEquals(90.0, right.relative, 1e-9)
        assertEquals(RelativeWind.Kind.CROSS_RIGHT, right.kind)
        // přes sever: jedu 350°, fouká od 20° = 30° zprava zepředu
        assertEquals(30.0, RelativeWind.of(20.0, 10.0, 350.0).relative, 1e-9)
        assertEquals(RelativeWind.Kind.CALM, RelativeWind.of(0.0, 2.0, 0.0).kind)
    }

    @Test
    fun dotazAOdpoved() {
        assertEquals(
            "https://api.open-meteo.com/v1/forecast?latitude=49.19&longitude=16.61&current=wind_speed_10m,wind_direction_10m&wind_speed_unit=kmh",
            WindRequest.url(49.19234, 16.6078),
        )
        val body = """{"latitude":49.2,"current_units":{"wind_speed_10m":"km/h"},"current":{"time":"2026-12-09T16:45","interval":900,"wind_speed_10m":14.3,"wind_direction_10m":215}}"""
        assertEquals(14.3 to 215.0, WindRequest.parse(body))
        assertNull(WindRequest.parse("""{"error":true}"""))
    }
}
