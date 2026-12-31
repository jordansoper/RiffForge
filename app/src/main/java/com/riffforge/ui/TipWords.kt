package com.riffforge.ui

import com.riffforge.model.Articulation
import com.riffforge.model.EffectType

/** What the tip on a control says: a few words of its own, or else its [description] if that says more than the [shown] text. */
fun tipFor(description: String, shown: String = ""): String? = ControlTips[description] ?: PlainTips.firstNotNullOfOrNull { (start, tip) -> tip.takeIf { description.startsWith(start) } }
    ?: description.takeIf { it.isNotBlank() && !it.equals(shown.trimEnd('▾', '…', ' '), true) }

private val ControlTips: Map<String, String> = mapOf(
    // The bar along the top.
    "Go to start" to "Back to the start", "Play" to "Play the song", "Stop" to "Stop playing", "Record" to "Record the selected track",
    "Keep what was just played" to "Keep what you just played", "Cycle" to "Loop part of the song", "Punch recording" to "Record only in a set range",
    "Select regions" to "Select several regions", "Scissors" to "Cut regions", "Metronome" to "Metronome click", "Count-in" to "Count in before recording",
    "Undo" to "Undo the last change", "Redo" to "Bring back what was undone", "Position" to "Where the playhead is", "Key of the song" to "Set the key of the song", "Audio status" to "Delay of the sound, and audio settings",
    // Tracks and pages.
    "Add track" to "Add a track", "Live Loops" to "Live Loops: play loops in any order", "Project menu" to "Projects, export and settings", "Automation" to "Show automation", "Region actions" to "What to do with the region",
    "Editor page" to "Edit the notes or audio of a region", "Chords page" to "Build chord progressions", "Beats page" to "Build drum beats and fills", "Tab page" to "Write guitar or bass tab", "Play page" to "Play the instrument on the screen", "Tracks" to "Show the tracks", "Show Live Loops" to "Show Live Loops",
    "Mixer page" to "Levels, panning and sends", "Plug-ins page" to "Sound and effects of the track", "Add bus" to "Add a bus for shared effects", "Punch range" to "Set where recording starts and stops",
    // Playing and techniques.
    "Octave down" to "An octave lower", "Octave up" to "An octave higher", "Power chord" to "Add the fifth and octave", "Rake" to "Rake across muted strings first", "Let ring" to "Let notes ring on",
    "Latch" to "Keep the chord going when you let go", "Arpeggiator" to "Play chords one note at a time", "Edit favourites" to "Choose which have their own button", "Instrument setup" to "Fretboard or keys, tuning and wheels",
    "Attack techniques" to "How the note is struck", "Pitch techniques" to "Bends, vibrato, whammy and trills", "Slides techniques" to "Slide into or out of the note", "Strum techniques" to "Picking, strumming and ringing",
    "Trill speed" to "How fast it trills", "Clear techniques" to "Play the note plainly again",
    "All notes off" to "Silence notes that hang", "Add samples" to "Add recordings to play", "Pitch and mod wheels" to "Show the pitch and mod wheels", "Fretboard" to "Play on a fretboard", "Edit pads" to "Change what each pad plays",
    "Write notes into regions" to "Turn what you hear into notes", "Draw tool" to "Add notes by tapping", "Select tool" to "Select notes", "Erase tool" to "Delete notes by tapping", "Notes of other tracks" to "Show notes of other tracks behind",
    "Hide colours" to "Close the colours", "Edit notes" to "Change the selected notes", "Flex mode" to "How the audio is stretched", "Tune notes" to "Pull notes into tune", "Edit audio" to "Change the audio",
    // The sampler.
    "Slice to keys" to "Cut a recording into one slice per key", "Spread by pitch" to "Place each by its pitch", "One key each" to "Give each its own key", "Reverse" to "Play it backwards", "Loop" to "Repeat while the key is held",
    "Recorded on" to "The key it was recorded on", "From" to "Lowest key that plays it", "To" to "Highest key that plays it",
    // Choices, whose names are not on the screen.
    "Chord size" to "How many notes in each chord", "Chord length" to "How long each chord lasts", "Voicing" to "How the notes are spread", "Strum" to "How quickly the notes follow each other", "Bass note" to "Which note is lowest",
    "Timekeeper" to "What keeps time: hat, ride…", "Feel" to "Straight, or with swing", "Human feel" to "Looser timing and strength", "How often to fill" to "How often a fill is played", "Meter" to "Time signature of the beats",
    "Step rate" to "How long each step lasts", "Pattern length" to "How many steps there are", "Pattern swing" to "Delay every other step", "Add a drum" to "Add a drum to the beat", "Add row" to "Add a note or drum to the pattern",
    "Pitch bend range" to "How far the wheel bends", "Something follows" to "Play something else afterwards", "Whole song" to "From the first note to the last", "Cycle range" to "Only the part that loops",
    "Open-source licences" to "Licences of what is included", "Add plug-in" to "Add an effect", "Chain presets" to "Save or load the whole chain", "Left hand" to "Whether the left hand plays bass notes",
) + mapOf(
    Articulation.Open to "Let the string ring", Articulation.PalmMute to "Palm mute: damped at the bridge", Articulation.Harmonic to "Harmonic: a bell-like tone", Articulation.Dead to "Dead note: a muted click", Articulation.Pinch to "Pinch harmonic: a squeal",
    Articulation.Legato to "Hammer-on or pull-off", Articulation.Slide to "Slide from the note before", Articulation.Tap to "Tap with the picking hand", Articulation.Scrape to "Scrape the pick along the string",
).mapKeys { it.key.label }

/** By how a description begins, where the rest is a setting that the control shows. */
private val PlainTips = listOf(
    "Snap " to "What notes snap to", "Tempo " to "Change the tempo", "Time signature " to "Change the time signature", "Pattern swing" to "Delay every other step", "Lane: " to "What the lane below shows",
    "Bend: " to "Bend the string", "By: " to "How far it bends", "Vibrato: " to "Shake the note", "Slide in: " to "Slide up or down to it", "Slide out: " to "Slide away at the end", "Whammy: " to "Use the tremolo bar",
    "Stroke: " to "Pick downwards or upwards", "Mute: " to "How firmly it is muted", "Tremolo: " to "Pick it again and again", "Trill: " to "Switch quickly between two frets", "Strum: " to "How quickly the strings follow",
    "Favourite: " to "Give it a button of its own", "Tuning: " to "Change the tuning or number of strings",
)

/** What a setting of a plug-in, synthesizer or player does. [of] is whose it is, where the same name means different things. */
fun knobTip(name: String, of: String = ""): String? = KnobTips["$of/$name"] ?: KnobTips[name]
fun knobTip(type: EffectType, p: Int): String? = when (type) {
    EffectType.GraphicEq -> if (p < 10) "Louder or quieter around ${type.params[p].name.replace("k", " k")}Hz".replace(Regex("(\\d)Hz"), "$1 Hz") else "Overall level"
    EffectType.MatchEq -> if (type.params[p].name.startsWith("Band")) "How far this band is moved" else knobTip(type.params[p].name, type.label)
    else -> knobTip(type.params[p].name, type.label)
}

private val KnobTips: Map<String, String> = mapOf(
    // Meant the same everywhere.
    "Mix" to "Balance of plain and changed sound", "Level" to "How loud it comes out", "Volume" to "How loud it is", "Gain" to "Louder or quieter", "Pan" to "Left or right", "Width" to "How wide it sounds",
    "Drive" to "How hard it is pushed", "Tone" to "Darker or brighter", "Dry" to "Level of the plain sound", "Dry sound" to "Keep or drop the plain sound", "Input" to "How loud it goes in",
    "Low cut" to "Removes lows below this", "High cut" to "Removes highs above this", "Key" to "The key it works in", "Scale" to "The scale it works in", "A4" to "Tuning reference, usually 440 Hz",
    "Kind" to "Which kind it is", "Hear" to "Listen to one part alone", "Hold" to "How long it stays", "Rate" to "How fast it moves", "Depth" to "How far it moves", "Sync" to "In time with the song, or free", "Stereo" to "Difference between left and right",
    "Shape" to "Shape of the movement", "Moves" to "What it moves", "Feedback" to "How much is fed back in", "Delay" to "How late the copy is", "Amount" to "How much of it",
    "Threshold" to "The level at which it starts to work", "Attack" to "How quickly it starts", "Release" to "How quickly it lets go", "Make-up" to "Makes up for lost level", "Ratio" to "How strongly it turns down",
    "Swing" to "Delays every other note", "Strength" to "How hard it plays", "Fills" to "How often fills are played", "Kick lock" to "How much of the riff the kick plays", "Humanize" to "Looser timing and strength", "Note length" to "Short and choppy, or joined",
    // Dynamics.
    "Noise Gate/Threshold" to "Quieter than this is shut out", "Noise Gate/Hold" to "How long it stays open", "Floor" to "How quiet it gets when shut", "Key low cut" to "Ignores lows when listening", "Noise Gate/Attack" to "How quickly it opens", "Noise Gate/Release" to "How quickly it shuts",
    "Compressor/Threshold" to "Louder than this is turned down", "Knee" to "Gentle or sudden start", "Sidechain" to "Another track that sets it off", "Voice from" to "The track whose voice it uses", "Key hears" to "Which part of the other track it hears", "Detector" to "Reacts to peaks or average level", "Style" to "Character of the compressor", "Auto gain" to "Makes up lost level by itself",
    "Ceiling" to "Nothing gets louder than this", "Limiter/Gain" to "Pushes the sound into the limit", "Low thresh." to "Where the lows are turned down", "Mid thresh." to "Where the mids are turned down", "High thresh." to "Where the highs are turned down",
    "Low to mid" to "Where lows end and mids begin", "Mid to high" to "Where mids end and highs begin", "Low level" to "Loudness of the lows", "Mid level" to "Loudness of the mids", "High level" to "Loudness of the highs",
    "Range" to "The most it turns down", "Turns down" to "Only the highs, or everything", "De-esser/Frequency" to "Where the S sounds are", "Transient Shaper/Attack" to "More or less punch", "Transient Shaper/Sustain" to "Longer or shorter tail",
    // Amps and drive.
    "Pedal" to "Which pedal it sounds like", "Amp/Gain" to "How much the amp distorts", "Bass" to "Level of the lows", "Mid" to "Level of the middle", "Treble" to "Level of the highs", "Presence" to "Bite at the very top", "Channel" to "Which amp it sounds like", "Cabinet" to "Which speaker it plays through",
    "Amp/Depth" to "Thump at the very bottom", "Sag" to "Softens hard playing", "Mic to edge" to "Microphone from centre to edge", "Neural Amp/Image" to "One amp, or one on each side", "Bits" to "Fewer bits, more grit", "Downsample" to "Fewer samples, more grit", "Jitter" to "Makes the grit uneven",
    // EQ and filters.
    "Low" to "Louder or quieter lows", "High" to "Louder or quieter highs", "Lo-mid" to "Louder or quieter low mids", "Hi-mid" to "Louder or quieter high mids", "Low freq" to "Where the lows begin", "High freq" to "Where the highs begin", "Lo-mid freq" to "Centre of the low mids", "Hi-mid freq" to "Centre of the high mids", "Mid freq" to "Centre of the mids",
    "Lo-mid Q" to "Narrow or wide low mids", "Hi-mid Q" to "Narrow or wide high mids", "Low slope" to "How steep the low cut is", "High slope" to "How steep the high cut is", "Low Q" to "How narrow the low band is", "Mid Q" to "How narrow the mid band is", "High Q" to "How narrow the high band is",
    "Low range" to "How far the lows are moved", "Mid range" to "How far the mids are moved", "High range" to "How far the highs are moved", "Dynamic EQ/Low thresh." to "When the low band starts to move", "Dynamic EQ/Mid thresh." to "When the mid band starts to move", "Dynamic EQ/High thresh." to "When the high band starts to move",
    "Dynamic EQ/Low freq" to "Centre of the low band", "Dynamic EQ/High freq" to "Centre of the high band", "Match EQ/Amount" to "How close it gets to the other sound", "Above" to "Adds sparkle above this", "Exciter/Amount" to "How much sparkle is made",
    "Cutoff" to "Where the filter cuts", "Resonance" to "Emphasis at the cutoff", "Envelope" to "How far loudness opens it", "LFO depth" to "How far it sweeps", "Type" to "What the filter lets through", "Slope" to "How steep the filter is",
    // Modulation.
    "Voices" to "How many copies", "Stages" to "How many notches it makes", "Centre" to "Middle of the sweep", "Tremolo/Image" to "Both sides together, or side to side", "Speed" to "How fast it is", "Drum/horn" to "Balance of low and high speaker", "Rotary Speaker/Speed" to "Slow, fast or stopped",
    "Beat Repeat/Length" to "Length of what is repeated", "Every" to "How often it happens", "Starts at" to "Where in that time it starts", "Lasts" to "How long it repeats", "Chance" to "How likely it is", "Beat Repeat/Fade" to "Each repeat gets quieter", "Pitch step" to "Each repeat moves in pitch", "Direction" to "Forwards or backwards", "The song" to "Goes on underneath, or not", "Now" to "Repeat right away",
    // Delay and reverb.
    "Time" to "Time between the echoes", "Delay/Feedback" to "How many echoes", "Wow" to "Wobbles like old tape", "Duck" to "Quieter while you play", "Size" to "How big the room is", "Damping" to "How quickly the highs fade", "Pre-delay" to "Gap before the room answers", "Movement" to "Keeps the tail alive", "Shimmer" to "Adds an octave to the tail", "Freeze" to "Holds the tail for ever",
    "Convolution Reverb/Length" to "Shortens the room's tail",
    // Pitch and voices.
    "Shift" to "Up or down in semitones", "Detune" to "Slightly out of tune", "2nd voice" to "Pitch of the second voice", "2nd level" to "Loudness of the second voice", "1st voice" to "Steps up or down in the scale", "1st level" to "Loudness of the first voice", "3rd voice" to "Pitch of the third voice", "3rd level" to "Loudness of the third voice",
    "1 down" to "Adds an octave below", "2 down" to "Adds two octaves below", "1 up" to "Adds an octave above", "Pitch Correction/Speed" to "Natural when slow, robotic when fast", "Pitch Correction/Amount" to "How close it is pulled into tune", "Ring Modulator/Frequency" to "What it is multiplied with",
    "Speaks" to "The sound that is made to speak", "Note" to "The note it speaks on", "Chord" to "The chord it speaks on", "Vocoder/Pitch" to "A set note, or that of the voice", "Bands" to "Fewer is more robotic", "Vocoder/Shift" to "Smaller or larger voice", "Consonants" to "How clear S and T are", "Human" to "Looser timing and tuning",
    // Tools.
    "Stereo Image/Spread" to "Makes mono sound wide", "Mono below" to "Lows below this are in the middle", "Balance" to "Left or right", "Channels" to "Swap, or listen to one side", "Invert" to "Turns the wave upside down", "Mute" to "Silences the channel here", "Output" to "Whether you hear it while tuning", "Target" to "The loudness you aim for",
    "Spectral/Amount" to "How strong the effect is", "Spectral/Threshold" to "Quieter than this is removed", "Spectral/Hold" to "Freeze the sound now",
    // The synthesizer.
    "Wave" to "Shape of the wave", "Tune" to "Up or down in pitch", "Fine" to "Fine tuning", "Pulse width" to "Hollow or full pulse wave", "Sub" to "Adds an octave below", "Noise" to "Adds hiss", "FM" to "The second bends the first", "Unison" to "How many voices play each note", "Spread" to "How wide the voices are",
    "Key follow" to "Higher notes are brighter", "Velocity" to "How much your touch matters", "Decay" to "How quickly it falls", "Sustain" to "Level while the key is held", "To pitch" to "How far it bends the pitch", "Fade-in" to "How slowly it comes in", "Keys" to "Several notes, or one at a time", "Glide" to "Slides from note to note",
    "Filter/Envelope" to "How far its envelope opens it", "Volume envelope/Release" to "How long it rings after you let go", "Filter envelope/Release" to "How slowly it closes afterwards", "Plays" to "While held, or to the end", "Same key" to "What samples on one key do", "Table" to "Which set of waves", "Position" to "Where in the waves it is", "Wavetable/Envelope" to "How far its envelope moves it",
    "Warp" to "How the wave is bent", "Warp amount" to "How far it is bent", "Order" to "Which operator bends which", "Operators/Feedback" to "How far one bends itself", "Sound/Kind" to "How the sound is made",
    "Operator 1/Ratio" to "Its pitch, times the note", "Operator 2/Ratio" to "Its pitch, times the note", "Operator 3/Ratio" to "Its pitch, times the note", "Operator 4/Ratio" to "Its pitch, times the note",
    "Grains/Plays" to "The recording, or grains of it", "Grains/Position" to "Where the grains are taken from", "Grains/Speed" to "How fast it moves through", "Grains/Length" to "Length of each grain", "A second" to "How many grains a second", "Spray" to "Takes them from around there", "Pitch ±" to "Each grain differs in pitch", "Grains/Spread" to "How wide the grains are", "Backwards" to "How many play backwards",
    // Drum pads, samples and Flex.
    "Drums/Length" to "Cuts the sound short", "Drums/Attack" to "Harder or softer hit", "Softest" to "Not played by softer notes", "Hardest" to "Not played by harder notes", "Loop fade" to "Smooths where it repeats", "Fine pitch" to "A little higher or lower", "Vibrato" to "More or less wobble", "Drift" to "More or less wandering", "Formant" to "Smaller or larger voice",
    "Chords/Spread" to "Time between the strings",
)
