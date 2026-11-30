package com.voicebook.reader.parser

/** The kind of space a scene takes place in, for the voice's room acoustics. */
enum class Space(val label: String) {
    OUTDOORS("Outdoors"),
    TINY("Small space"),
    ROOM("Room"),
    HALL("Large hall"),
    THEATER("Theater / auditorium"),
    CHURCH("Church / cathedral"),
    CAVE("Cave / tunnel")
}

/**
 * Works out where each scene takes place (outdoors, a small room, a great hall, a church...) from
 * the narration, with the same rules as [AmbienceDetector]. Unknown stays null (no effect).
 */
object SpaceDetector {

    class Result(val perSentence: Array<Space?>, val scenes: List<SceneRules.Scene<Space>>) {
        fun at(index: Int): Space? = perSentence.getOrNull(index)
    }

    private val FIGURATIVE = listOf(
        """\b(no|any|some|more|less|enough|plenty of|make|made|leave|left|give|gave) room\b""",
        """\broom (for|to)\b""",
        """\b(hall of fame|hallmark|stage (of|in)|on the stage of|at this stage|at that stage|early stages?|stages? of)\b""",
        """\b(in|into|out of) (the )?open\b(?! air)""",
        """\b(church|chapel)(es)? (of england|of rome|doctrine|teaching|law)\b""",
        """\b(go(ing)?|went) to church\b""",
        """\b(in|out of|outside) (his|her|their|my|your) (mind|head|heart)\b"""
    ).map { Regex(it) }

    private val CLUES: List<SceneClue<Space>> =
        sceneClues(
            Space.OUTDOORS,
            "outside|outdoors|out of doors|open air|in the open" to 2.0,
            "street|streets|road|lane|avenue|square|alley" to 1.0,
            "garden|gardens|lawn|park|field|fields|meadow|meadows|orchard|yard|courtyard" to 1.2,
            "sky|clouds|sun|sunshine|sunlight|moon|stars|horizon" to 0.8,
            "hill|hills|hillside|valley|moor|moors|heath|cliffs?|mountains?" to 1.2,
            "forest|woods|trees|beach|shore|river|riverbank|deck" to 1.0,
            "rode|riding|galloped|walked along|strolled|marched" to 0.6,
            "wind|rain|snow|breeze" to 0.6
        ) + sceneClues(
            Space.TINY,
            "closet|cupboard|wardrobe|pantry|larder|cubby|cubbyhole|alcove|niche" to 3.0,
            "cell|prison cell|lift|elevator|phone box|telephone booth|booth|sentry box" to 2.5,
            "(inside|in) the (carriage|coach|cab|car|compartment|tent|hut|cabin)" to 2.5,
            "carriage|coach|cab|compartment|cabin|hut|tent|hovel|garret|attic|cellar" to 0.8,
            "cramped|narrow|tiny|poky|low ceiling|low-ceilinged|confined|stuffy" to 1.2
        ) + sceneClues(
            Space.ROOM,
            "room|rooms|bedroom|bed-room|sitting-room|sitting room|drawing-room|drawing room|parlou?r|study|library|kitchen|office|chamber|apartment|apartments|lodgings|flat" to 1.8,
            "cottage|house|indoors|inside|upstairs|downstairs" to 0.8,
            "door|window|windows|fireplace|hearth|mantelpiece|table|sofa|armchair|chair|bed|carpet|curtains?" to 0.5,
            "candle|candles|lamp|lamplight" to 0.6
        ) + sceneClues(
            Space.HALL,
            "great hall|hall|halls|ballroom|ball-room|banqueting|banquet hall|gallery|galleries|courtroom|court-room|dining hall|refectory|throne room|throne-room" to 2.5,
            "lobby|vestibule|atrium|foyer|staircase|grand staircase|corridor|corridors|warehouse|barn|station|ward" to 1.5,
            "palace|mansion|castle|museum|hotel" to 1.0,
            "vast|huge|immense|lofty|high ceiling|high-ceilinged|echoing|marble floor|marble" to 1.0
        ) + sceneClues(
            Space.THEATER,
            "theatre|theater|theatres|theaters|auditorium|opera|opera-house|opera house|music hall|concert hall|lecture hall|lecture theatre|amphitheatre|amphitheater" to 3.0,
            "stage|footlights|curtain rose|curtain fell|the stalls|the pit|the gallery|boxes|orchestra|audience|applause|performance|rehearsal" to 1.5
        ) + sceneClues(
            Space.CHURCH,
            "church|cathedral|chapel|minster|basilica|synagogue|mosque" to 3.0, "abbey|temple|monastery|convent" to 1.5,
            "nave|aisle|altar|pews?|pulpit|choir|chancel|transept|cloisters?|vestry|organ|vaulted|stained glass|stained-glass" to 1.5,
            "congregation|sermon|hymns?|vespers|preacher|clergyman|parson|vicar|curate" to 0.8
        ) + sceneClues(
            Space.CAVE,
            "caves?|cavern|caverns|grotto|grottoes|tunnels?|underground|subterranean|catacombs?|crypts?|dungeons?|sewer|sewers|mine shaft|mineshaft|the mine|well shaft" to 3.0,
            "stalactites?|stalagmites?|rock walls?|stone walls?|echo(ed|es|ing)?|damp|dripp(ed|ing)|torchlight|torch" to 1.0
        )

    private val INDOOR_STOP =
        """\b(went|stepped|came|ran|hurried|walked|rushed|burst) out(side)?\b|\bout (into|onto) the\b|\b(left|leaving) the (house|room|building|church|chapel|theatre|theater|hall|cottage|inn)\b"""

    private val STOPS: Map<Space, Regex> = mapOf(
        Space.OUTDOORS to Regex("""\b(went|stepped|came|ran|hurried|walked) (in|inside|indoors|back in)\b|\b(entered|into) the (house|room|building|church|chapel|theatre|theater|hall|cottage|inn|cave|tunnel)\b"""),
        Space.TINY to Regex("""$INDOOR_STOP|\b(got|climbed|stepped) out of the (carriage|coach|cab|car|cupboard|closet)\b"""),
        Space.ROOM to Regex(INDOOR_STOP),
        Space.HALL to Regex(INDOOR_STOP),
        Space.THEATER to Regex(INDOOR_STOP),
        Space.CHURCH to Regex(INDOOR_STOP),
        Space.CAVE to Regex("""\b(out of|left|emerged from|leaving) the (cave|cavern|tunnel|mine|dungeon|crypt|sewer)\b|\b(daylight|open air|fresh air)\b""")
    )

    private val rules = SceneRules(
        kinds = Space.entries,
        clues = CLUES,
        figurative = FIGURATIVE,
        stops = STOPS,
        // an ordinary room is mentioned all the time: it needs a bit more to start and gives way easily
        startScore = mapOf(Space.ROOM to 3.5, Space.OUTDOORS to 3.5, Space.TINY to 3.5, Space.CHURCH to 3.5),
        hold = mapOf(Space.ROOM to 60),
        defaultHold = 90,
        takeoverRatio = 1.4
    )

    fun analyze(sentences: List<SceneRules.Input>): Result {
        val r = rules.analyze(sentences)
        return Result(r.perSentence.toTypedArray(), r.scenes)
    }
}
