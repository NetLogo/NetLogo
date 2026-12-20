// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.app.tools

import java.awt.EventQueue
import java.time.Instant
import javax.swing.AbstractListModel

import org.nlogo.core.{ ExtensionInfo, LibraryInfo, PackageInfo }

import scala.concurrent.{ ExecutionContext, Future }
import scala.concurrent.duration.DurationInt

import sttp.client4.DefaultFutureBackend
import sttp.client4.quick.{ quickRequest, UriContext }
import sttp.model.Uri

class LibraryListModel(filterInfo: (LibraryInfo, String) => Boolean) extends AbstractListModel[LibraryInfo] {
  private implicit val ec: ExecutionContext = ExecutionContext.global

  private var extensions: Seq[ExtensionInfo] = Seq()
  private var packages: Seq[PackageInfo] = Seq()

  private var filtered = Seq[LibraryInfo]()

  private var filterText = ""

  private var latestRequest = 0L

  override def getElementAt(index: Int): LibraryInfo =
    filtered(index)

  override def getSize: Int =
    filtered.size

  def setExtensions(extensions: Seq[ExtensionInfo]): Unit = {
    this.extensions = extensions

    filter(filterText)
  }

  def filter(text: String): Unit = {
    val trimmed: String = text.trim

    if (trimmed != filterText && trimmed.nonEmpty) {
      filterText = trimmed

      fetchPackages(trimmed).foreach {
        case (packages, time) if validRequest(time) =>
          this.packages = packages

          EventQueue.invokeLater(() => finalizeFilter(trimmed))

        case _ =>
      }
    } else {
      filterText = trimmed

      finalizeFilter(trimmed)
    }
  }

  private def finalizeFilter(text: String): Unit = {
    filtered = (extensions ++ packages).filter(filterInfo(_, text)).sortBy(_.uploadTime)

    fireContentsChanged(this, 0, filtered.size)
  }

  private def fetchPackages(text: String): Future[(Seq[PackageInfo], Long)] = synchronized {
    val time: Long = System.currentTimeMillis

    if (time - latestRequest < 250)
      Future.successful(packages)

    latestRequest = time

    val url: Uri = uri"https://packages.netlogo.org/api/v1/packages?keyword=$text"

    quickRequest.get(url).readTimeout(5.seconds).send(DefaultFutureBackend()).collect {
      case response if response.isSuccess && validRequest(time) =>
        (ujson.read(response.body).obj("data").arr.map(_.obj).map { json =>
          PackageInfo(json("name").str, json("displayName").str, json("versions").arr(0).str,
                      json("shortDescription").str, Instant.parse(json("publishedAt").str).toEpochMilli)
        }.toSeq, time)
    }
  }

  private def validRequest(time: Long): Boolean = synchronized {
    latestRequest <= time
  }
}
