/*
 * Copyright 2026 Karsa contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.camera

import java.util.Locale

/** Localized English and Indonesian names for the 80 COCO object categories. */
internal object CocoObjectLabels {
  data class LabelEntry(val key: String, val en: String, val id: String)

  val ALL: List<LabelEntry> =
    listOf(
      LabelEntry("person", "Person", "Orang"),
      LabelEntry("bicycle", "Bicycle", "Sepeda"),
      LabelEntry("car", "Car", "Mobil"),
      LabelEntry("motorcycle", "Motorcycle", "Motor"),
      LabelEntry("airplane", "Airplane", "Pesawat"),
      LabelEntry("bus", "Bus", "Bus"),
      LabelEntry("train", "Train", "Kereta"),
      LabelEntry("truck", "Truck", "Truk"),
      LabelEntry("boat", "Boat", "Perahu"),
      LabelEntry("traffic light", "Traffic light", "Lampu lalu lintas"),
      LabelEntry("fire hydrant", "Fire hydrant", "Hidran kebakaran"),
      LabelEntry("stop sign", "Stop sign", "Rambu berhenti"),
      LabelEntry("parking meter", "Parking meter", "Meteran parkir"),
      LabelEntry("bench", "Bench", "Bangku"),
      LabelEntry("bird", "Bird", "Burung"),
      LabelEntry("cat", "Cat", "Kucing"),
      LabelEntry("dog", "Dog", "Anjing"),
      LabelEntry("horse", "Horse", "Kuda"),
      LabelEntry("sheep", "Sheep", "Domba"),
      LabelEntry("cow", "Cow", "Sapi"),
      LabelEntry("elephant", "Elephant", "Gajah"),
      LabelEntry("bear", "Bear", "Beruang"),
      LabelEntry("zebra", "Zebra", "Zebra"),
      LabelEntry("giraffe", "Giraffe", "Jerapah"),
      LabelEntry("backpack", "Backpack", "Ransel"),
      LabelEntry("umbrella", "Umbrella", "Payung"),
      LabelEntry("handbag", "Handbag", "Tas tangan"),
      LabelEntry("tie", "Tie", "Dasi"),
      LabelEntry("suitcase", "Suitcase", "Koper"),
      LabelEntry("frisbee", "Frisbee", "Frisbi"),
      LabelEntry("skis", "Skis", "Ski"),
      LabelEntry("snowboard", "Snowboard", "Papan seluncur salju"),
      LabelEntry("sports ball", "Ball", "Bola"),
      LabelEntry("kite", "Kite", "Layangan"),
      LabelEntry("baseball bat", "Baseball bat", "Tongkat bisbol"),
      LabelEntry("baseball glove", "Baseball glove", "Sarung tangan bisbol"),
      LabelEntry("skateboard", "Skateboard", "Papan luncur"),
      LabelEntry("surfboard", "Surfboard", "Papan selancar"),
      LabelEntry("tennis racket", "Tennis racket", "Raket tenis"),
      LabelEntry("bottle", "Bottle", "Botol"),
      LabelEntry("wine glass", "Wine glass", "Gelas anggur"),
      LabelEntry("cup", "Cup", "Gelas"),
      LabelEntry("fork", "Fork", "Garpu"),
      LabelEntry("knife", "Knife", "Pisau"),
      LabelEntry("spoon", "Spoon", "Sendok"),
      LabelEntry("bowl", "Bowl", "Mangkuk"),
      LabelEntry("banana", "Banana", "Pisang"),
      LabelEntry("apple", "Apple", "Apel"),
      LabelEntry("sandwich", "Sandwich", "Roti lapis"),
      LabelEntry("orange", "Orange", "Jeruk"),
      LabelEntry("broccoli", "Broccoli", "Brokoli"),
      LabelEntry("carrot", "Carrot", "Wortel"),
      LabelEntry("hot dog", "Hot dog", "Hot dog"),
      LabelEntry("pizza", "Pizza", "Piza"),
      LabelEntry("donut", "Donut", "Donat"),
      LabelEntry("cake", "Cake", "Kue"),
      LabelEntry("chair", "Chair", "Kursi"),
      LabelEntry("couch", "Couch", "Sofa"),
      LabelEntry("potted plant", "Potted plant", "Tanaman pot"),
      LabelEntry("bed", "Bed", "Tempat tidur"),
      LabelEntry("dining table", "Dining table", "Meja makan"),
      LabelEntry("toilet", "Toilet", "Toilet"),
      LabelEntry("tv", "TV", "TV"),
      LabelEntry("laptop", "Laptop", "Laptop"),
      LabelEntry("mouse", "Computer mouse", "Mouse komputer"),
      LabelEntry("remote", "Remote", "Remot"),
      LabelEntry("keyboard", "Keyboard", "Keyboard"),
      LabelEntry("cell phone", "Phone", "Ponsel"),
      LabelEntry("microwave", "Microwave", "Microwave"),
      LabelEntry("oven", "Oven", "Oven"),
      LabelEntry("toaster", "Toaster", "Pemanggang roti"),
      LabelEntry("sink", "Sink", "Wastafel"),
      LabelEntry("refrigerator", "Refrigerator", "Kulkas"),
      LabelEntry("book", "Book", "Buku"),
      LabelEntry("clock", "Clock", "Jam"),
      LabelEntry("vase", "Vase", "Vas"),
      LabelEntry("scissors", "Scissors", "Gunting"),
      LabelEntry("teddy bear", "Teddy bear", "Boneka beruang"),
      LabelEntry("hair drier", "Hair dryer", "Pengering rambut"),
      LabelEntry("toothbrush", "Toothbrush", "Sikat gigi"),
    )

  /** Common Indonesian/English synonyms used in voice or text target search. */
  private val SYNONYMS: Map<String, String> =
    mapOf(
      "hp" to "cell phone",
      "handphone" to "cell phone",
      "telepon" to "cell phone",
      "smartphone" to "cell phone",
      "phone" to "cell phone",
      "cangkir" to "cup",
      "mug" to "cup",
      "manusia" to "person",
      "wajah" to "person",
      "orang" to "person",
      "meja" to "dining table",
      "table" to "dining table",
      "tanaman" to "potted plant",
      "bunga" to "potted plant",
      "tas" to "backpack",
      "bag" to "backpack",
      "televisi" to "tv",
      "television" to "tv",
      "kasur" to "bed",
      "bola" to "sports ball",
      "ball" to "sports ball",
      "kucing" to "cat",
      "anjing" to "dog",
      "botol" to "bottle",
      "buku" to "book",
      "kursi" to "chair",
      "sepeda" to "bicycle",
      "mobil" to "car",
      "motor" to "motorcycle",
      "sepada motor" to "motorcycle",
      "sepeda motor" to "motorcycle",
    )

  private val BY_KEY: Map<String, LabelEntry> = ALL.associateBy { it.key }

  /** Quick choices shown first in the target object picker. */
  val QUICK_KEYS: List<String> =
    listOf("person", "cup", "bottle", "cell phone", "book", "cat", "dog", "chair", "laptop", "potted plant", "car", "backpack")

  fun isIndonesian(locale: Locale = Locale.getDefault()): Boolean =
    locale.language.equals("id", ignoreCase = true) || locale.language.equals("in", ignoreCase = true)

  fun displayName(rawLabel: String, locale: Locale = Locale.getDefault()): String {
    val key = rawLabel.trim().lowercase(Locale.ROOT)
    val entry = BY_KEY[key] ?: return rawLabel.replaceFirstChar { it.titlecase(locale) }
    return if (isIndonesian(locale)) entry.id else entry.en
  }

  /** Matches an English or Indonesian query against COCO labels and synonyms. */
  fun findMatchingCategory(query: String): String? {
    val normalized = query.trim().lowercase(Locale.ROOT)
    if (normalized.isEmpty()) return null
    if (BY_KEY.containsKey(normalized)) return normalized
    SYNONYMS[normalized]?.let { return it }
    ALL.firstOrNull {
      it.en.equals(normalized, ignoreCase = true) || it.id.equals(normalized, ignoreCase = true)
    }?.let { return it.key }
    SYNONYMS.entries.firstOrNull { normalized.contains(it.key) }?.let { return it.value }
    return ALL.firstOrNull {
      it.en.lowercase(Locale.ROOT).contains(normalized) ||
        it.id.lowercase(Locale.ROOT).contains(normalized) ||
        it.key.contains(normalized)
    }?.key
  }
}
