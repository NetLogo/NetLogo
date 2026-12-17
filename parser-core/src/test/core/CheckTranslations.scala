// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.core

object CheckTranslations {
  def main(args: Array[String]): Unit = {
    val pkg: String = args(0)
    val keys: Iterable[Seq[String]] = LocaleContext.readEntries(LocaleReader.readLines("en").toSeq).keys

    args.drop(1).foreach { lang =>
      val missing: Iterable[String] = keys.collect {
        case key if LocaleContext.getString(lang, key) == key =>
          key.mkString("{}")
      }

      if (missing.nonEmpty)
        println(s"Missing keys for $lang in package $pkg:\n  ${missing.mkString("\n  ")}")
    }
  }
}
