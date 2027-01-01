package dev.roundgauge.map

import dev.roundgauge.fixed
import kotlin.math.max
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Turns a vector tile with the layers of Shortbread (https://shortbread-tiles.org/schema/1.0/) into one with those of OpenMapTiles
 * (https://openmaptiles.org/schema/), which the map, the search and the gauge read. Shortbread has no heights of buildings.
 */
object Shortbread {
    enum class Layers { OPEN_MAP_TILES, SHORTBREAD }

    /** The layers of a map file, from the part "json" of its description. Null: others */
    fun layers(json: String): Layers? {
        val ids = try {
            Json.parseToJsonElement(json).jsonObject["vector_layers"]?.jsonArray?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.content }
        } catch (_: IllegalArgumentException) { null } // no JSON, or another form
        return when {
            ids == null -> null
            "transportation" in ids -> Layers.OPEN_MAP_TILES
            "streets" in ids && "street_labels" in ids -> Layers.SHORTBREAD
            else -> null
        }
    }

    private class Made(val layer: String, val tags: List<Pair<String, Any>>)

    /** What a layer becomes. keys: the only ones that are read. make gets their values, String, Boolean or Double, and gives null for what is of no use */
    private class Rule(keys: String, val make: (List<Any?>) -> Made?) {
        val keys = keys.split(' ').filter { it != "" }
    }

    /** Empty: nothing of it is of use */
    fun openMapTiles(d: ByteArray): ByteArray {
        val r = Fields(d)
        val out = LinkedHashMap<String, Out>()
        while (r.more) {
            val top = r.key()
            if (top == 26) layer(r.sub(), out) else r.skip(top)
        }
        val all = Bytes()
        for ((name, layer) in out) all.field(26, layer.done(name))
        return all.done()
    }

    private fun layer(l: Fields, out: MutableMap<String, Out>) {
        var name = ""
        var extent = 4096L
        val keys = mutableListOf<String>()
        val values = mutableListOf<Any>()
        val features = mutableListOf<Fields>()
        while (l.more) when (val key = l.key()) {
            10 -> name = l.string()
            18 -> features += l.sub()
            26 -> keys += l.string()
            34 -> values += value(l.sub())
            40 -> extent = l.varint()
            else -> l.skip(key)
        }
        val rule = RULES[name] ?: return
        val slots = keys.map { rule.keys.indexOf(it) }
        for (f in features) {
            val found = arrayOfNulls<Any>(rule.keys.size)
            var type = 0L
            var geometry: Fields? = null
            while (f.more) when (val key = f.key()) {
                18 -> {
                    val t = f.sub()
                    while (t.more) {
                        val k = t.varint()
                        val v = t.varint()
                        if (k in slots.indices && v in values.indices && slots[k.toInt()] >= 0) found[slots[k.toInt()]] = values[v.toInt()]
                    }
                }
                24 -> type = f.varint()
                34 -> geometry = f.sub()
                else -> f.skip(key)
            }
            if (geometry == null) continue
            val made = rule.make(found.asList()) ?: continue
            val to = out.getOrPut(made.layer) { Out(extent) }
            if (to.extent == extent) to.add(made.tags, type, geometry)
        }
    }

    private fun value(r: Fields): Any {
        var v: Any = ""
        while (r.more) when (val key = r.key()) {
            10 -> v = r.string()
            21 -> v = Float.fromBits(r.fixed(4).toInt()).toDouble()
            25 -> v = Double.fromBits(r.fixed(8))
            32, 40 -> v = r.varint().toDouble()
            48 -> v = unzigzag(r.varint()).toDouble()
            56 -> v = r.varint() == 1L
            else -> r.skip(key)
        }
        return v
    }

    // What becomes what

    private fun text(v: Any?) = (v as? String)?.takeIf { it != "" }
    private fun name(v: List<Any?>) = text(v[0]) ?: text(v[1])
    private fun made(layer: String, vararg tags: Pair<String, Any?>) = Made(layer, tags.mapNotNull { (name, v) -> v?.let { name to it } }) // null: not there

    private fun table(lines: String) = lines.split("; ").flatMap { line ->
        val (to, from) = line.split(": ")
        from.split(' ').map { it to to }
    }.toMap()

    private val STREETS = table("motorway: motorway; trunk: trunk; primary: primary; secondary: secondary; tertiary: tertiary; " +
        "minor: unclassified residential living_street road; service: service; rail: rail narrow_gauge")
    private val COVER = table("wood: forest; farmland: farmland farmyard orchard vineyard allotments plant_nursery greenhouse_horticulture; " +
        "grass: grass grassland meadow wet_meadow park garden golf_course village_green recreation_ground heath scrub playground cemetery grave_yard")
    private val USE = table("residential: residential; commercial: commercial; retail: retail; industrial: industrial")
    private val SITES = table("school: school; university: university; college: college; hospital: hospital; stadium: stadium sports_center sports_centre")
    private val TOWNS = table("city: city capital state_capital; town: town; village: village; hamlet: hamlet; suburb: suburb; neighbourhood: neighbourhood quarter")
    /** The classes of the places: those of the kinds that are not named here are the kinds themselves */
    private val SHOPS = table("grocery: supermarket deli delicatessen department_store greengrocer marketplace; clothing_store: bag clothes; " +
        "alcohol_shop: alcohol beverages wine; bakery: bakery; car: car car_repair car_parts tyres motorcycle; ice_cream: ice_cream")
    private val PLACES = table("bank: bank bureau_de_change; atm: atm; hospital: hospital clinic nursing_home; police: police; fuel: fuel charging_station; fire_station: fire_station; " +
        "pharmacy: pharmacy; grocery: marketplace; lodging: hotel motel bed_and_breakfast guest_house hostel chalet alpine_hut camp_site caravan_site; restaurant: restaurant; " +
        "fast_food: fast_food food_court; cafe: cafe; ice_cream: ice_cream; bar: bar nightclub; beer: pub biergarten; stadium: stadium; museum: museum gallery; theatre: theatre arts_centre; " +
        "cinema: cinema; attraction: attraction viewpoint theme_park aquarium; castle: castle; zoo: zoo; school: school kindergarten; college: college university; parking: parking")
    /** The class and the subclass */
    private val STOPS = mapOf("aerodrome" to ("airport" to "airport"), "station" to ("railway" to "station"),
        "ferry_terminal" to ("ferry_terminal" to "ferry_terminal"), "bus_station" to ("bus_station" to "bus_station"))
    /** Too many and of no use to a driver */
    private val SMALL = ("bench waste_basket waste_disposal recycling bicycle_parking bicycle_rental vending_machine hunting_stand telephone post_box drinking_water toilets shelter grit_bin " +
        "fountain clock artwork information picnic_site swimming_pool pitch playground garden memorial wayside_cross wayside_shrine surveillance tower water_well emergency_phone fire_hydrant").split(' ').toSet()

    private val WATER = Rule("kind") { v ->
        val kind = text(v[0]) ?: "ocean"
        if (kind == "glacier") null else made("water", "class" to if (kind == "water") "lake" else kind)
    }

    private val RULES = mapOf(
        "ocean" to WATER,
        "water_polygons" to WATER,
        "water_lines" to Rule("kind tunnel") { v -> if (v[1] == true) null else text(v[0])?.let { made("waterway", "class" to it) } },
        "land" to Rule("kind") { v ->
            val kind = text(v[0])
            COVER[kind]?.let { made("landcover", "class" to it, "subclass" to kind) } ?: USE[kind]?.let { made("landuse", "class" to it) }
        },
        "sites" to Rule("kind") { v -> SITES[text(v[0])]?.let { made("landuse", "class" to it) } },
        "buildings" to Rule("") { made("building") },
        "streets" to Rule("kind link tunnel bridge oneway service") { v ->
            STREETS[text(v[0])]?.let { c ->
                made("transportation", "class" to c, "ramp" to if (v[1] == true) 1.0 else null, "brunnel" to if (v[2] == true) "tunnel" else if (v[3] == true) "bridge" else null,
                    "oneway" to if (v[4] == true) 1.0 else null, "service" to if (c == "service") text(v[5]) else null)
            }
        },
        "street_labels" to Rule("name_en name ref kind") { v ->
            val c = STREETS[text(v[3])?.removeSuffix("_link")]
            val ref = text(v[2])?.trimStart('\n')?.substringBefore('\n')?.takeIf { it != "" }
            if (c == null || c == "rail" || name(v) == null && ref == null) null else made("transportation_name", "class" to c, "name" to name(v), "ref" to ref)
        },
        "pois" to Rule("name_en name amenity shop tourism leisure historic") { v ->
            val name = name(v)
            val shop = text(v[3])
            if (shop != null) made("poi", "class" to (SHOPS[shop] ?: "shop"), "subclass" to shop, "name" to name)
            else listOf(v[2], v[4], v[5], v[6]).mapNotNull(::text).firstOrNull { it !in SMALL && (it in PLACES || name != null) }
                ?.let { made("poi", "class" to (PLACES[it] ?: it), "subclass" to it, "name" to name) }
        },
        "public_transport" to Rule("name_en name kind") { v ->
            val (c, sub) = STOPS[text(v[2])] ?: return@Rule null
            name(v)?.let { made("poi", "class" to c, "subclass" to sub, "name" to it) }
        },
        "place_labels" to Rule("name_en name kind population") { v ->
            val c = TOWNS[text(v[2])]
            val people = (v[3] as? Double)?.takeIf { it.isFinite() } ?: 0.0
            // 2: more than a million people, 14: nobody knows how many
            val rank = max(1, 14 - 2 * (max(1.0, people).toLong().toString().length - 1))
            if (c == null || name(v) == null) null else made("place", "class" to c, "rank" to rank.toDouble(), "name" to name(v))
        },
    )

    // Writing

    private class Out(val extent: Long) {
        private val keys = HashMap<String, Int>()
        private val values = HashMap<Any, Int>()
        private val start = Bytes()
        private val body = Bytes()

        fun add(tags: List<Pair<String, Any>>, type: Long, geometry: Fields) {
            val t = Bytes()
            for ((name, value) in tags) {
                t.varint(keys.getOrPut(name) { start.field(26, name); keys.size }.toLong())
                t.varint(values.getOrPut(value) { start.field(34, packed(value)); values.size }.toLong())
            }
            val f = Bytes()
            if (t.size > 0) f.field(18, t)
            f.byte(24)
            f.varint(type)
            f.byte(34)
            f.varint(geometry.size.toLong())
            geometry.copyTo(f)
            body.field(18, f)
        }

        private fun packed(value: Any) = Bytes().apply {
            if (value is Double) {
                byte(40)
                varint(value.toLong())
            } else field(10, value as String)
        }

        fun done(name: String) = Bytes().apply {
            byte(120)
            byte(2)
            field(10, name)
            put(start.done())
            put(body.done())
            byte(40)
            varint(extent)
        }
    }
}
