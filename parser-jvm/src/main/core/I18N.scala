// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.core

import java.util.Locale

object I18N {

  // if the users locale from the preferences is available, use it.
  LocaleContext.setLocale(localeFromPreferences.getOrElse {
    // if not, see if the default (from the OS or JVM) is available. if so, use it.
    // otherwise, fall back.
    localeIfAvailable(Locale.getDefault).getOrElse(Locale.US)
  })

  def availableLocales: Array[Locale] =
    Locale.getAvailableLocales.filter(LocaleReader.isAvailable)

  def localeIfAvailable(loc: Locale): Option[Locale] =
    Option(loc).filter(LocaleReader.isAvailable)

  // loads the locale data from the users preferences
  // but only if that locale is available.
  def localeFromPreferences: Option[Locale] = {
    def getPref(p: String): Option[String] =
      try {
        Option(NetLogoPreferences.get(p, "")).filter(_.nonEmpty)
      }
      catch {
        // security manager might say no
        case _: SecurityException =>
          None
      }
    (getPref("user.language"), getPref("user.country")) match {
      case (Some(l), Some(r)) => localeIfAvailable(Locale.of(l, r))
      case (Some(l), _) => localeIfAvailable(Locale.of(l))
      case _ => None
    }
  }

}
