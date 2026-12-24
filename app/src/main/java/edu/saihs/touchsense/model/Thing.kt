package edu.saihs.touchsense.model

import androidx.annotation.StringRes
import edu.saihs.touchsense.R

/**
 * Things the recognition can name, to say what the hand is reaching for. [names] are the model's own class names.
 * The model knows more, but only names it got right at least once in the tests are shown (tools/pc_vision/README.md);
 * the others become "an object", or the kind of sharp object.
 */
enum class Thing(@param:StringRes val labelRes: Int, private vararg val names: String) {
    CUP(R.string.thing_cup, "cup"),
    GLASS(R.string.thing_glass, "wine glass"),
    BOTTLE(R.string.thing_bottle, "bottle"),
    CAN(R.string.thing_can, "tin can"),
    BOWL(R.string.thing_bowl, "bowl"),
    PLATE(R.string.thing_plate, "plate"),
    POT(R.string.thing_pot, "cooking pot"),
    SPOON(R.string.thing_spoon, "spoon"),
    FORK(R.string.thing_fork, "fork"),
    CHOPSTICKS(R.string.thing_chopsticks, "chopsticks"),
    SPATULA(R.string.thing_spatula, "spatula"),
    TONGS(R.string.thing_tongs, "tongs"),
    CUTTING_BOARD(R.string.thing_cutting_board, "cutting board"),
    TRAY(R.string.thing_tray, "tray"),
    FOOD(R.string.thing_food, "food"),
    APPLE(R.string.thing_apple, "apple"),
    BANANA(R.string.thing_banana, "banana"),
    ORANGE(R.string.thing_orange, "orange fruit"),
    PHONE(R.string.thing_phone, "cell phone"),
    REMOTE(R.string.thing_remote, "remote control"),
    MOUSE(R.string.thing_mouse, "computer mouse"),
    KEYBOARD(R.string.thing_keyboard, "keyboard"),
    LAPTOP(R.string.thing_laptop, "laptop"),
    HEADPHONES(R.string.thing_headphones, "headphones"),
    CAMERA(R.string.thing_camera, "camera"),
    BOOK(R.string.thing_book, "book"),
    PEN(R.string.thing_pen, "pen", "pen nib", "fountain pen", "pencil", "mechanical pencil", "marker"),
    TAPE(R.string.thing_tape, "adhesive tape"),
    BAG(R.string.thing_bag, "bag"),
    KEY(R.string.thing_key, "key"),
    GLASSES(R.string.thing_glasses, "eyeglasses"),
    WATCH(R.string.thing_watch, "wristwatch"),
    TOOTHBRUSH(R.string.thing_toothbrush, "toothbrush"),
    TISSUE(R.string.thing_tissue, "napkin"),
    CANDLE(R.string.thing_candle, "candle"),
    PLANT(R.string.thing_plant, "potted plant"),
    TOY(R.string.thing_toy, "toy"),
    FAUCET(R.string.thing_faucet, "faucet"),
    KNIFE(R.string.thing_knife, "knife", "kitchen knife", "utility knife", "box cutter"),
    SCISSORS(R.string.thing_scissors, "scissors"),
    PLIERS(R.string.thing_pliers, "pliers", "wire cutter"),
    SCREWDRIVER(R.string.thing_screwdriver, "screwdriver");

    companion object {
        private val byName = entries.flatMap { thing -> thing.names.map { it to thing } }.toMap()

        /** Null for class names that are not shown and for [BODY] parts. */
        fun of(name: String): Thing? = byName[name]

        /** People and hands: nothing to reach for. */
        val BODY = setOf("person", "face", "hand", "finger", "fingernail", "thumb")
    }
}
