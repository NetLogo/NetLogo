// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.api

import java.nio.file.{ Files, Path, Paths }

import org.nlogo.core.{ BundledModule, CompilationEnvironment, Femto, FileModule, FrontEndInterface, ImportPathPrefix,
                        LocaleContext, StructureDeclarations },
  StructureDeclarations.{ Declaration, Export, Import, Procedure }

import scala.concurrent.duration.DurationInt
import scala.util.{ Success, Try }

import sttp.client4.{ DefaultSyncBackend, Response }
import sttp.client4.quick.{ quickRequest, UriContext }

import ujson.Obj

object PackageVerifier {
  private val frontEnd: FrontEndInterface = Femto.scalaSingleton("org.nlogo.parse.FrontEnd")

  def verify(root: Path, environment: CompilationEnvironment): Try[VerifyResult] = Try {
    val deps: Seq[DepSpec] = try {
      PackageUtils.readDeps(Files.readString(root.resolve("package.ini")))
    } catch {
      case _ =>
        throw new VerifyException(loc"Package does not contain a configuration file (package.ini).")
    }

    var lockedDeps = Map[(String, String), String]()
    var missingDeps = Map[String, String]()

    var size = 0L
    var hasModule = false

    Files.walk(root).forEach { path =>
      if (!Files.isDirectory(path)) {
        if (Files.isSymbolicLink(path))
          throw new VerifyException(loc"Packages cannot contain symbolic links.")

        size += Files.size(path)

        if (size > 10_000_000)
          throw new VerifyException(loc"Packages cannot exceed 10MB in total file size.")

        val name: String = path.getFileName.toString.toUpperCase

        if (name.endsWith(".NLM")) {
          val module: String = name.stripSuffix(".NLM")

          val decls: Seq[Declaration] = try {
            frontEnd.findDeclarations(Files.readString(path), name)
          } catch {
            case _ =>
              throw new VerifyException(loc"Module $module has syntax errors.")
          }

          val imports: Seq[Import] = decls.collect {
            case imp: Import => imp
          }

          imports.foreach { imp =>
            val pathPrefix: Option[ImportPathPrefix] = imp.pathPrefix
            val comps: Seq[String] = imp.pathComponents
            val full: String = comps.mkString(":")

            environment.resolveModulePath(Some(path.toString), pathPrefix, comps, false) match {
              case Success(FileModule(pref, file, _, _)) =>
                val prefix: Path = Paths.get(pref)
                val path: Path = Paths.get(file)

                if (prefix == PackageManager.remotePackagesPath || prefix == PackageManager.localPackagesPath) {
                  PackageUtils.createSpec(prefix.relativize(path).getName(0).toString).foreach {
                    case PackageSpec(name, version) =>
                      if (!deps.exists(_.name == name)) {
                        throw new VerifyException(loc"""|Module $module imports $name, which is not listed as a
                                                        |dependency of the current package.""")
                      }

                      if (!deps.exists(_.isValid(version))) {
                        throw new VerifyException(loc"""|Module $module imports $name, which is listed as a dependency
                                                        |of the current package, but with an incompatible version
                                                        |specification.""")
                      }

                      lockedDeps += (((name.toLowerCase, version.toString), module))
                  }
                } else if (root.relativize(path).toString.startsWith("..")) {
                  throw new VerifyException(loc"Module $module imports $full, which is outside of the package.")
                }

              case Success(BundledModule(_, _)) =>
                throw new VerifyException(loc"Module $module imports $full, which is not from a published package.")

              case _ =>
                missingDeps += ((full.toLowerCase, module))
            }
          }

          val exports: Seq[Export] = decls.collect {
            case exp: Export => exp
          }

          if (exports.isEmpty)
            throw new VerifyException(loc"Module $module does not export any procedures.")

          val procs: Seq[Procedure] = decls.collect {
            case proc: Procedure => proc
          }

          exports.foreach(_.exportedNames.find { exp =>
            !procs.exists(_.name.name.toUpperCase == exp.name.toUpperCase)
          }.foreach { exp =>
            throw new VerifyException(loc"Module $module exports procedure ${exp.name}, which does not exist.")
          })

          hasModule = true
        }
      }
    }

    if (!hasModule)
      throw new VerifyException(loc"Packages must contain at least one module (.nlm) file.")

    val url: String = Option(System.getenv("PV_RESOLVE_URL")).getOrElse("https://packages.netlogo.org/api/v1/resolve")

    val response: Response[String] = quickRequest.post(uri"$url")
                                                 .contentType("application/json")
                                                 .readTimeout(10.seconds)
                                                 .body(ujson.write(Obj(
                                                   "specs" -> (lockedDeps.keys.map { (name, version) =>
                                                     Obj(
                                                       "name" -> name,
                                                       "version" -> version
                                                     )
                                                   } ++ missingDeps.keys.map { name =>
                                                    Obj(
                                                      "name" -> name
                                                    )
                                                   })
                                                 ))).send(DefaultSyncBackend())

    if (!response.isSuccess)
      throw new Exception(loc"Failed to connect to package repository server.")

    val error: Option[String] = {
      try {
        ujson.read(response.body)("results").arr.map(_.obj).flatMap { json =>
          val name: String = json("name").str
          val version: String = json("version").strOpt.orElse(json("resolved").objOpt.flatMap(_("version").strOpt))
                                  .getOrElse("")
          val module: String = lockedDeps.get((name, version)).getOrElse(missingDeps(name))

          json("status").str match {
            case "unpublished" =>
              Some(loc"Module $module imports $name version $version, which is not a published version of $name.")

            case "unknown" =>
              Some(loc"Module $module imports $name, which is not a published package.")

            case _ =>
              None
          }
        }.headOption
      } catch {
        case _ =>
          throw new Exception(loc"Received invalid response from package repository server.")
      }
    }

    error.foreach(message => throw new VerifyException(message))

    VerifyResult(ujson.write(lockedDeps.keys, 2) + "\n", size)
  }
}

case class VerifyResult(lock: String, size: Long)

class VerifyException(message: String) extends Exception(message)
