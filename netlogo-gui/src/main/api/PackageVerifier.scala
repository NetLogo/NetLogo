// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.api

import java.nio.file.{ Files, Path, Paths }

import org.nlogo.core.{ BundledModule, CompilationEnvironment, Femto, FileModule, FrontEndInterface, LocaleContext,
                        StructureDeclarations }, StructureDeclarations.{ Declaration, Export, Import, Procedure }

import scala.util.{ Success, Try }

object PackageVerifier {
  private val frontEnd: FrontEndInterface = Femto.scalaSingleton("org.nlogo.parse.FrontEnd")

  def verify(root: Path, environment: CompilationEnvironment,
             knownPackages: Map[String, Seq[String]]): Try[VerifyResult] = Try {

    val deps: Seq[DepSpec] = try {
      PackageUtils.readDeps(Files.readString(root.resolve("package.ini")))
    } catch {
      case _ =>
        throw new Exception(loc"Package does not contain a configuration file (package.ini).")
    }

    var lockedDeps = Map[String, String]()
    var size = 0L
    var hasModule = false

    Files.walk(root).forEach { path =>
      if (!Files.isDirectory(path)) {
        if (Files.isSymbolicLink(path))
          throw new Exception(loc"Packages cannot contain symbolic links.")

        size += Files.size(path)

        if (size > 10_000_000)
          throw new Exception(loc"Packages cannot exceed 10MB in total file size.")

        val name: String = path.getFileName.toString.toUpperCase

        if (name.endsWith(".NLM")) {
          val module: String = name.stripSuffix(".NLM")

          val decls: Seq[Declaration] = try {
            frontEnd.findDeclarations(Files.readString(path), name)
          } catch {
            case _ =>
              throw new Exception(loc"Module $module has syntax errors.")
          }

          val imports: Seq[Import] = decls.collect {
            case imp: Import => imp
          }

          imports.foreach { imp =>
            val comps: Seq[String] = imp.pathComponents
            val full: String = comps.mkString(":")

            environment.resolveModulePath(Some(path.toString), comps, false) match {
              case Success(FileModule(pref, file, _, _)) =>
                val prefix: Path = Paths.get(pref)
                val path: Path = Paths.get(file)

                if (prefix == PackageManager.remotePackagesPath || prefix == PackageManager.localPackagesPath) {
                  PackageUtils.createSpec(prefix.relativize(path).getName(0).toString).foreach {
                    case PackageSpec(name, version) =>
                      if (!deps.exists(_.name == name)) {
                        throw new Exception(loc"""|Module $module imports $name, which is not listed as a dependency of
                                                  |the current package.""")
                      }

                      if (!deps.exists(_.isValid(version))) {
                        throw new Exception(loc"""|Module $module imports $name, which is listed as a dependency of the
                                                  |current package, but with an incompatible version specification.""")
                      }

                      if (!knownPackages.get(name).exists(_.contains(version.toString)))
                        throw new Exception(loc"Module $module imports $name, which is not a published package.")

                      lockedDeps += ((name, version.toString))
                  }
                } else if (root.relativize(path).toString.startsWith("..")) {
                  throw new Exception(loc"Module $module imports $full, which is outside of the package.")
                }

              case Success(BundledModule(_, _)) =>
                throw new Exception(loc"Module $module imports $full, which is not from a published package.")

              case _ =>
                throw new Exception(loc"Module $module imports $full, which cannot be found.")
            }
          }

          val exports: Seq[Export] = decls.collect {
            case exp: Export => exp
          }

          if (exports.isEmpty)
            throw new Exception(loc"Module $module does not export any procedures.")

          val procs: Seq[Procedure] = decls.collect {
            case proc: Procedure => proc
          }

          exports.foreach(_.exportedNames.find { exp =>
            !procs.exists(_.name.name.toUpperCase == exp.name.toUpperCase)
          }.foreach { exp =>
            throw new Exception(loc"Module $module exports procedure ${exp.name}, which does not exist.")
          })

          hasModule = true
        }
      }
    }

    if (!hasModule)
      throw new Exception(loc"Packages must contain at least one module (.nlm) file.")

    VerifyResult(ujson.write(lockedDeps, 2) + "\n", size)
  }
}

case class VerifyResult(lock: String, size: Long)
