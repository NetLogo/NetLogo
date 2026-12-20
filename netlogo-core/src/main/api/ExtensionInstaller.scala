// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.api

import java.io.IOException
import java.net.HttpURLConnection
import java.nio.file.{ Files, FileVisitResult, Path, SimpleFileVisitor, StandardCopyOption }
import java.nio.file.attribute.BasicFileAttributes

import net.lingala.zip4j.ZipFile

import org.nlogo.core.ExtensionInfo

private[api] class ExtensionInstaller(userExtPath: Path, unloadExtensions: () => Unit) {

  def install(ext: ExtensionInfo): Unit = {

    val conn = ext.downloadURL.openConnection.asInstanceOf[HttpURLConnection]

    if (conn.getResponseCode == 200) {

      val urlPath  = ext.downloadURL.getPath.stripSuffix("/")
      val basename = urlPath.substring(urlPath.lastIndexOf('/') + 1).dropRight(4)
      val zipPath  = Files.createTempFile(basename, ".zip")
      Files.copy(conn.getInputStream, zipPath, StandardCopyOption.REPLACE_EXISTING)

      val extDir = userExtPath.resolve(ext.name)
      if (!Files.isDirectory(extDir))
        Files.createDirectory(extDir)
      else
        unloadExtensions()

      new ZipFile(zipPath.toFile).extractAll(extDir.toString)
      Files.delete(zipPath)

    } else {
      throw new IOException
    }

  }

  def uninstall(ext: ExtensionInfo): Unit = {

    val extDir = userExtPath.resolve(ext.name)

    if (Files.exists(extDir))

      Files.walkFileTree(extDir, new SimpleFileVisitor[Path] {

        override def visitFile(file: Path, attrs: BasicFileAttributes) = delete(file)
        override def postVisitDirectory(dir: Path, ex: IOException)    = delete(dir)

        private def delete(path: Path) = {
          Files.delete(path)
          FileVisitResult.CONTINUE
        }

      })

  }

}
