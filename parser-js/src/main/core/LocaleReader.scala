// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.core

import java.util.Locale

object LocaleReader {
  private val available: Map[String, Seq[String]] =
    Map( "de" -> Resource.lines("/i18n/de.po")
       , "en" -> Resource.lines("/i18n/en.po")
       , "es" -> Resource.lines("/i18n/es.po")
       , "ja" -> Resource.lines("/i18n/ja.po")
       , "pt" -> Resource.lines("/i18n/pt.po")
       , "ru" -> Resource.lines("/i18n/ru.po")
       , "zh" -> Resource.lines("/i18n/zh.po")
       )

  def isAvailable(locale: Locale): Boolean =
    available.contains(locale.getLanguage)

  def readLines(lang: String): Seq[String] =
    available(lang)
}
