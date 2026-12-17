// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.core

import java.util.Locale

object LocaleContext {
  private var currentLocale: Locale = Locale.US

  private var strings = Map[String, Map[Seq[String], Seq[String]]]()

  def getLocale: Locale =
    currentLocale

  def setLocale(locale: Locale): Unit = {
    currentLocale = locale
  }

  private def getString(lang: String, input: Seq[String]): Seq[String] = {
    if (!strings.contains(lang)) {
      try {
        strings += ((lang, readEntries(LocaleReader.readLines(lang).toSeq)))
      } catch {
        case _ =>
          strings += ((lang, Map()))
      }
    }

    strings.get(lang).flatMap(_.get(input).filter(_.exists(_.nonEmpty))).getOrElse(input)
  }

  private def readEntries(lines: Seq[String]): Map[Seq[String], Seq[String]] = {
    if (lines.nonEmpty) {
      val (msgid, rest) = readSection(lines, "msgid")
      val (msgstr, rest2) = readSection(rest, "msgstr")

      readEntries(rest2) + ((msgid, msgstr))
    } else {
      Map()
    }
  }

  private def readSection(lines: Seq[String], which: String): (Seq[String], Seq[String]) = {
    val (sectionLines, rest) = lines.dropWhile(!_.startsWith(which)).span { line =>
      line.startsWith(which) || line.startsWith("\"")
    }

    val combined: String = sectionLines.map(s"^($which )?\"".r.replaceFirstIn(_, "").stripSuffix("\""))
                             .filter(_.nonEmpty).mkString(" ")

    (StringContext.processEscapes(combined).split("\\{\\}").toSeq, rest)
  }

  @scala.annotation.static
  def format(parts: Seq[String], args: Seq[String]): String = {
    val stripped: Seq[String] = parts.map(_.split('\n').map("\\s*\\|".r.replaceFirstIn(_, "")).mkString(" "))

    StringContext.processEscapes(getString(currentLocale.getLanguage, stripped).zip(args :+ "").map(_ + _).mkString)
  }
}

implicit class LocaleContext(sc: StringContext) extends AnyVal {
  // use this context for strings that should be localized. for multi line strings, each line should begin with a `|`
  // so that excess whitespace can be removed correctly, like with `stripMargin`. line breaks will be converted to
  // spaces unless `\n` is included at the end of the line. (Isaac B 11/17/26)
  def loc(args: Any*): String =
    LocaleContext.format(sc.parts, args.map(_.toString))

  // use this context for strings whose translation in one or more languages is not the same as the translation for
  // another identical untranslated string. strings in this context must be followed by a unique identifier in square
  // brackets, which will not appear in the translated string. for example, if locuq"Yippee [1]" appears in one file
  // and locuq"Yippee [2]" appears in another file, they will be listed separately in the resulting PO files instead of
  // being merged into one entry. (Isaac B 12/3/26)
  def locuq(args: Any*): String =
    LocaleContext.format(sc.parts, args.map(_.toString))
}
