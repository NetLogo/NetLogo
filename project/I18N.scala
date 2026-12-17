import com.github.javaparser.{ ParserConfiguration, StaticJavaParser }
import com.github.javaparser.ast.expr.{ MethodCallExpr, StringLiteralExpr, TextBlockLiteralExpr }

import java.nio.file.{ Files, Path, StandardOpenOption }

import sbt.{ Compile, inputKey, taskKey, Test }
import sbt.Keys.{ baseDirectory, fullClasspath, sources }

import scala.collection.JavaConverters.asScalaBufferConverter
import scala.meta.{ Input, Source, Term, XtensionCollectionLikeUI, XtensionDialectApply, XtensionParseDialectInput,
                    XtensionSyntax }
import scala.meta.dialects.Scala37

object I18N {
  private val extractStrings = taskKey[Unit]("extract localized strings into a PO template file")
  private val checkTranslations = inputKey[Unit]("find missing translations in PO files")

  val settings = Seq(
    extractStrings := {
      val base: Path = baseDirectory.value.toPath.toAbsolutePath
      val root: Path = base.getParent

      StaticJavaParser.setConfiguration(new ParserConfiguration {
        setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
      })

      val javaEntries: Seq[Entry] = (Compile / sources).value.filter(_.getName.endsWith(".java")).flatMap { file =>
        val relative: String = root.relativize(file.toPath.toAbsolutePath).toString.replace("\\\\", "/")
        val result = StaticJavaParser.parse(file)

        result.findAll(classOf[MethodCallExpr]).asScala.collect {
          case expr: MethodCallExpr if expr.getName.asString == "loc" || expr.getName.asString == "locuq" =>
            expr.getArguments.getFirst.get match {
              case arg: StringLiteralExpr =>
                Entry(relative, expr.getBegin.get.line, Seq(arg.asString.replace("\"", "\\\"")),
                      expr.getName.asString == "locuq")

              case arg: TextBlockLiteralExpr =>
                Entry(relative, expr.getBegin.get.line, formatMessage(arg.asString), expr.getName.asString == "locuq")
            }
        }
      }

      val scalaEntries: Seq[Entry] = (Compile / sources).value.filter(_.getName.endsWith(".scala")).flatMap { file =>
        val path: Path = file.toPath.toAbsolutePath
        val relative: String = root.relativize(path).toString.replace("\\\\", "/")
        val input: Input = Input.VirtualFile(file.getAbsolutePath, Files.readString(path))
        val source: Source = Scala37(input).parse[Source].get

        source.collect {
          case term @ Term.Interpolate(Term.Name(name), parts, args) if name.startsWith("loc") =>
            val message: String = parts.zip(args.map(_ => s"{}") :+ "").map {
              case (part, arg) =>
                part.syntax + arg
            }.mkString

            val escaped: String = {
              if (term.tokens(1).syntax == "\"") {
                StringContext.processEscapes(message).replace("\n", "\\n")
              } else {
                message.replace("\\", "\\\\").replace("\\\\n", "\\n")
              }
            }

            Entry(relative, term.pos.startLine + 1, formatMessage(escaped), name == "locuq")
        }
      }

      val entries: Seq[Entry] = javaEntries ++ scalaEntries

      val outDir: Path = base.resolve("resources/i18n")

      Files.createDirectories(outDir)
      Files.writeString(outDir.resolve("netlogo.pot"), formatEntries(entries, false), StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING)
      Files.writeString(outDir.resolve("en.po"), formatEntries(entries, true), StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING)
    },

    checkTranslations := {
      Running.makeMainTask("org.nlogo.core.CheckTranslations", classpath = (Test / fullClasspath)).evaluated
    }
  )

  private def formatMessage(message: String): Seq[String] =
    message.replace("\"", "\\\"").split('\n').map("\\s*\\|".r.replaceFirstIn(_, ""))

  private def formatEntries(entries: Seq[Entry], copyStr: Boolean): String = {
    entries.groupBy(_.msgid).toSeq.sortBy(_._1.mkString(" ")).map {
      case (idLines, entries) =>
        val header: String = entries.map {
          case Entry(path, line, _, _) =>
            s"#: $path:$line"
        }.sorted.mkString("\n")

        val msgid: String = {
          if (idLines.size > 1) {
            idLines.mkString("\"\"\n\"", "\"\n\"", "\"")
          } else {
            "\"" + idLines.head + "\""
          }
        }

        val msgstr: String = {
          if (copyStr) {
            if (entries.exists(_.unique)) {
              "\\s*\\[[^\\]]+\\]\"$".r.replaceFirstIn(msgid, "\"")
            } else {
              msgid
            }
          } else {
            "\"\""
          }
        }

        s"""$header\nmsgid $msgid\nmsgstr $msgstr"""
    }.mkString("", "\n\n", "\n")
  }

  private case class Entry(path: String, line: Int, msgid: Seq[String], unique: Boolean)
}
