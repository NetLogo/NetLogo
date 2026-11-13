// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.workspace

import java.io.File
import java.nio.file.{ Files, FileVisitOption, Path, Paths }
import java.util.Locale

import org.nlogo.api.{ DepSpec, FileIO, PackageManager => APIPM, PackageSpec, PackageUtils, VersionSpec }
import org.nlogo.core.{ FileModule, ImportPathPrefix, LocaleContext, ResolvedModule }
import org.nlogo.util.PathUtils

import scala.util.{ Failure, Success, Try }

trait AbstractCompilationEnvironment {

  def resolvePath(path: String): String

  def getModuleVersion(from: Option[PackageSpec], name: String): Option[VersionSpec]
  def setModuleVersion(from: Option[PackageSpec], name: String, version: VersionSpec): Unit

  private def distanceTo(path: Path, filename: String): Option[Int] = {
    if (path == null) {
      None
    } else if (Files.isRegularFile(path.resolve(filename))) {
      Some(0)
    } else {
      distanceTo(path.getParent, filename).map(_ + 1)
    }
  }

  def resolveModulePath(currentFile: Option[String], importPathPrefix: Option[ImportPathPrefix],
                        modulePath: Seq[String], save: Boolean): Try[ResolvedModule] = {

    val localPathBase = s"${resolvePath(currentFile.flatMap(x => Option(Paths.get(x).getParent).map(_.toString))
                                                   .getOrElse(""))}/"
    val distanceToPackageIni = distanceTo(Paths.get(localPathBase), "package.ini")
    val isPackageRootRelative = importPathPrefix.map(_ == ImportPathPrefix.PackageRoot).getOrElse(false)

    val upCount = importPathPrefix match {
      case Some(ImportPathPrefix.Up(n)) => n
      case Some(ImportPathPrefix.PackageRoot) => distanceToPackageIni.getOrElse(0)
      case _ => 0
    }

    val crossesPackageIni = distanceToPackageIni match {
      case Some(n) => upCount > n
      case None => false
    }

    if (isPackageRootRelative && distanceToPackageIni.isEmpty) {
      return Failure(new Exception(loc"""|Attempting to import a module relative to the package root, but the importing
                                         |file is not in a package"""))
    }

    if (crossesPackageIni)
      return Failure(new Exception(loc"Cannot go up beyond package boundary"))

    val localPathPrefix =
      Prefix(s"$localPathBase${"../" * upCount}", false)
    val repoPathPrefixes =
      Seq(Prefix(s"${APIPM.localPackagesPath.toString}/", true), Prefix(s"${APIPM.remotePackagesPath.toString}/", true))
    val pathPrefixes: Seq[Prefix] =
      if (upCount > 0) Seq(localPathPrefix) else localPathPrefix +: repoPathPrefixes

    val currentModule: Option[PackageSpec] = currentFile.flatMap(file => Option(new File(file).getParentFile))
                                               .flatMap(PackageUtils.createSpec)

    val name: String = modulePath.head.toLowerCase

    pathPrefixes.foldLeft(Failure(new Exception(loc"Could not find ${modulePath.mkString(":")}")): Try[ResolvedModule]) {
      case (p, Prefix(prefix, versioned)) =>
        if (p.isSuccess) { // If we already found some paths, just return those.
          p
        } else {
          val maybePath: Try[String] = {
            if (versioned) {
              getModuleVersion(currentModule, name) match {
                case Some(version) if Files.exists(Paths.get(s"$prefix$name-$version")) =>
                  Success(resolvePath(s"$prefix$name-$version/${modulePath.tail.mkString("/")
                                                                  .toLowerCase(Locale.ROOT)}"))

                case Some(version) =>
                  Failure(new Exception(loc"Could not find ${modulePath.mkString(":")} version ${version}"))

                case _ =>
                  val spec: Option[DepSpec] = currentModule.flatMap(readModuleVersion(prefix, _, name))

                  val paths: Array[File] = Option(new File(prefix).listFiles).getOrElse(Array[File]()).filter {
                    PackageUtils.packageMatches(_, name, spec)
                  }

                  if (paths.nonEmpty) {
                    val root: File = paths.maxBy(PackageUtils.versionSpec)

                    if (save)
                      PackageUtils.versionSpec(root).foreach(setModuleVersion(currentModule, name, _))

                    Success(resolvePath(s"$prefix${root.getName}/${modulePath.tail.mkString("/")
                                                                     .toLowerCase(Locale.ROOT)}"))
                  } else {
                    val nameVersion: String = modulePath.mkString(":") +
                      spec.fold("")(dep => s" ${dep.comp.text} ${dep.version}")

                    Failure(new Exception(loc"Could not find $nameVersion"))
                  }
              }
            } else {
              Success(resolvePath(s"$prefix${modulePath.mkString("/").toLowerCase(Locale.ROOT)}"))
            }
          }.map(PathUtils.standardize)

          maybePath.flatMap { path =>
            // If the path points to a file, just return that file.
            val (pathWithExt, siblings) = if (FileIO.isRegularFile(s"$path.nlm")) {
              (s"$path.nlm", Seq(s"$path.nlm"))
            } else {
              (path, Seq())
            }

            // If the path points to a directory, search for module files in subdirectories. Note that there can be a file
            // and a directory "foo.nlm" and "foo" at the same level where "foo" is an arbitrary string, so we need to
            // check both cases separately. -- 2026-09-28 Kritphong M
            val descendants = if (FileIO.isDirectory(path)) {
              import scala.jdk.CollectionConverters.IteratorHasAsScala
              val fileIterator = Files.walk(Paths.get(path), FileVisitOption.FOLLOW_LINKS).iterator.asScala
              val isModuleFile = (x: Path) => Files.isRegularFile(x) && x.getFileName.toString.toLowerCase.endsWith(".nlm")
              fileIterator.filter(isModuleFile).map(_.toString).map(PathUtils.standardize).toSeq
            } else {
              Seq()
            }

            if (siblings.nonEmpty || descendants.nonEmpty) {
              Success(FileModule(PathUtils.standardize(resolvePath(prefix)), pathWithExt, siblings ++ descendants,
                                 versioned))
            } else {
              p
            }
          }
        }
    }

  }

  private def readModuleVersion(prefix: String, from: PackageSpec, name: String): Option[DepSpec] = {
    val path: Path = Paths.get(prefix).resolve(s"$from/package.ini")

    if (Files.exists(path)) {
      PackageUtils.readDeps(Files.readString(path)).find(_.name == name)
    } else {
      None
    }
  }

  private case class Prefix(path: String, versioned: Boolean)

}
