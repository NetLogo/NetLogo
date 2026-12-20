// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.api

import java.io.File
import java.net.{ URI, URL }
import java.nio.file.{ Files, FileAlreadyExistsException, Path, Paths }

import scala.concurrent.{ Await, ExecutionContext, Future }
import scala.concurrent.duration.{ Duration, DurationInt }
import scala.util.Try

import com.typesafe.config.{ Config, ConfigException, ConfigFactory, ConfigRenderOptions, ConfigValueFactory }

import org.nlogo.core.{ ExtensionInfo, LibraryManager => CoreLibraryManager, PackageDetails, PackageInfo }

import scala.concurrent.ExecutionContext.Implicits.global

import sttp.client4.DefaultFutureBackend
import sttp.client4.quick.{ quickRequest, UriContext }
import sttp.model.Uri

import ujson.Obj

object LibraryManager {

  private val libsLocationSite = "https://ccl.northwestern.edu/netlogo/config"
  private val libsLocation     = "libraries-location.conf"
  private val allLibsName      = "libraries.conf"
  private val bundledsConfig   = ConfigFactory.parseResources("system/bundled-libraries.conf")

  private val branchURLFuture = {

    val baseURLOptF =
      if (LibraryInfoDownloader.enabled)
        LibraryInfoDownloader(URI.create(s"$libsLocationSite/$libsLocation").toURL).map(
          _.flatMap {
            case (file, _) =>
              Try(ConfigFactory.parseFile(file).getString("location")).toOption
          }
        )
      else
        Future(None)

    baseURLOptF.map {
      opt =>
        val baseURL = opt.getOrElse(bundledsConfig.getString("fallback-libraries-location"))
        URI.create(s"$baseURL/refs/heads/${APIVersion.version}").toURL
    }

  }

  private val metadataURLFuture: Future[URL] = branchURLFuture.map(url => URI.create(s"$url/$allLibsName").toURL)

  private var loadedOnce = false

  private def reloadMetadata(isFirstLoad: Boolean, complete: () => Unit): Future[Unit] = {
    // If not first load (user clicked a button) or metadata not loaded once, load it!
    // This is an attempt to avoid multiple redundant remote fetches during test runs.
    // -JeremyB April 2019
    if (!isFirstLoad || !loadedOnce) {
      metadataURLFuture.map {
        metadataURL =>
          LibraryInfoDownloader.invalidateCache(metadataURL)
          LibraryInfoDownloader(metadataURL).foreach {
            case Some(file, rewrite) if rewrite => complete()
            case _                              => ()
          }
          loadedOnce = true
      }
    } else {
      Future(complete())
    }
  }
}

class LibraryManager(userPkgPath: Path, userExtPath: Path, unloadExtensions: () => Unit) extends CoreLibraryManager {

  import LibraryManager.{ allLibsName, bundledsConfig }

  private type InfoChangeCallback = Seq[ExtensionInfo] => Unit

  private val userInstalledsPath = FileIO.perUserExtensionFile("installed-libraries.conf").toString
  private val extInstaller       = new ExtensionInstaller(userExtPath, unloadExtensions)
  private val pkgInstaller       = new PackageInstaller(userPkgPath, getDetails)

  private var extensions          = Seq[     ExtensionInfo]()
  private var infoChangeCallbacks = Seq[InfoChangeCallback]()

  private var packageDetails = Map[String, PackageDetails]()

  val allLibsPath = FileIO.perUserExtensionFile(allLibsName).toString

  if (!Files.exists(Paths.get(userInstalledsPath)))
    // Concurrency during testing can cause the above check to be true but the exception to still be thrown,
    // so ignore it if it happens. -Jeremy B April 2019
    try {
      Files.createFile(Paths.get(userInstalledsPath))
    } catch {
      case _: FileAlreadyExistsException =>
    }

  reloadMetadata(true)

  def getExtensionInfos: Seq[ExtensionInfo] = extensions

  override def lookupExtension(name: String, version: String): Option[ExtensionInfo] =
    extensions.find(ext => ext.name == name)

  override def installExtension(ext: ExtensionInfo): Unit = {
    if (LibraryInfoDownloader.enabled) {
      extInstaller.install(ext)
      updateInstalledVersion("extensions", ext)
    }
  }

  def uninstallExtension(ext: ExtensionInfo): Unit = {
    if (LibraryInfoDownloader.enabled) {
      extInstaller.uninstall(ext)
      updateInstalledVersion("extensions", ext, uninstall = true)
    }
  }

  def packageExists(pkg: PackageInfo): Boolean =
    Files.exists(userPkgPath.resolve(s"${pkg.name}-${pkg.version}"))

  def getDetails(info: PackageInfo): PackageDetailsRequest = {
    packageDetails.get(info.name).map(PackageDetailsCached(_)).getOrElse {
      val url: Uri = uri"https://packages.netlogo.org/api/v1/packages/${info.name}"

      PackageDetailsFetched(quickRequest.get(url).readTimeout(5.seconds).send(DefaultFutureBackend()).collect {
        case response if response.isSuccess =>
          val json: Obj = ujson.read(response.body).obj("latest").obj

          val dets = PackageDetails(json("longDescription").str, json("homepage").strOpt.map(url => new URI(url).toURL),
                                    json("license").str, new URI(json("bundleUrl").str).toURL, Map())

          packageDetails += ((info.name, dets))

          dets
      })
    }
  }

  override def installPackage(pkg: PackageInfo): Unit = {
    if (LibraryInfoDownloader.enabled) {
      pkgInstaller.install(pkg)
      installDeps(pkg)
    }
  }

  def uninstallPackage(pkg: PackageInfo): Unit = {
    if (LibraryInfoDownloader.enabled)
      pkgInstaller.uninstall(pkg)
  }

  override def reloadMetadata(): Unit = reloadMetadata(false)

  def reloadMetadata(isFirstLoad: Boolean = false, useBundled: Boolean = true): Unit = {
    LibraryManager.reloadMetadata(isFirstLoad, () => updateLists(new File(allLibsPath), isFirstLoad, useBundled))
  }

  def onLibInfoChange(callback: InfoChangeCallback): Unit = {
    infoChangeCallbacks = infoChangeCallbacks :+ callback
  }

  def updateMetadata(): Future[Unit] = {
    LibraryManager.metadataURLFuture.map {
      metadataURL =>
        LibraryInfoDownloader(metadataURL).flatMap {
          _.flatMap {
            case (file, true) => Option(updateLists(file))
            case _            => None
          }.getOrElse(Future.unit)
        }
    }
  }

  def updateLists(configFile: File, isFirstLoad: Boolean = false, useBundled: Boolean = true): Future[Unit] = {

    try {

      val config = ConfigFactory.parseFile(configFile)
      val installedLibsConf = if (useBundled)
        ConfigFactory.parseFile(new File(userInstalledsPath)).withFallback(bundledsConfig)
      else
        ConfigFactory.parseFile(new File(userInstalledsPath))

      Future(updateList(config, installedLibsConf, useBundled))

    } catch {
      case ex: ConfigException =>
        if (isFirstLoad)
          // In case only the local copy got messed up somehow -- EL 2018-06-02
          LibraryManager.metadataURLFuture.map(url => LibraryInfoDownloader.invalidateCache(url))
        else
          throw new MetadataLoadingException(ex)
    }

  }

  private def updateList(config: Config, installedLibsConf: Config, useBundled: Boolean): Future[Unit] = {

    import scala.jdk.CollectionConverters.ListHasAsScala

    def getStringOption(c: Config, path: String, default: Option[String] = None): Option[String] =
      if (c.hasPath(path)) Option(c.getString(path)) else default

    def toExtensionInfo(config: Config, branchURL: URL, category: String): ExtensionInfo = {
      val name        = config.getString("name")
      val codeName    = config.getString("codeName")
      val shortDesc   = config.getString("shortDescription")
      val longDesc    = config.getString("longDescription")
      val version     = config.getString("version")

      val homepage    = URI.create(config.getString("homepage")).toURL

      val installedVersionPath = s"""$category."$codeName".installedVersion"""
      val installedVersion     = getStringOption(installedLibsConf, installedVersionPath)
      val bundled              = useBundled && bundledsConfig.hasPath(installedVersionPath) && installedVersion.isEmpty
      val minNetLogoVersion    = getStringOption(config, "minNetLogoVersion")

      ExtensionInfo( name, codeName, shortDesc, longDesc, version, homepage, bundled, installedVersion
                   , minNetLogoVersion, branchURL, 0 )
    }

    def processCategory(category: String, branchURL: URL): Seq[ExtensionInfo] = {
      config.getConfigList(category).asScala.map(x => toExtensionInfo(x, branchURL, category)).toSeq
    }

    LibraryManager.branchURLFuture.map {
      branchURL => {
        extensions = processCategory("extensions", branchURL)
        infoChangeCallbacks.foreach(_.apply(extensions))
      }

    }

  }

  private def updateInstalledVersion(category: String, ext: ExtensionInfo, uninstall: Boolean = false) = synchronized {

    val userInstalleds = ConfigFactory.parseFile(new File(userInstalledsPath))

    val updatedInstalleds =
      if (uninstall)
        userInstalleds.withoutPath(s"""$category."${ext.name}"""")
      else
        userInstalleds.withValue(
          s"""$category."${ext.name}".installedVersion"""
        , ConfigValueFactory.fromAnyRef(ext.version)
        )

    val renderOpts    = ConfigRenderOptions.defaults.setOriginComments(false)
    val newInstalleds = updatedInstalleds.root.render(renderOpts)
    FileIO.writeFile(userInstalledsPath, newInstalleds, false)

    updateLists(new File(allLibsPath), false)

  }

  private def installDeps(info: PackageInfo): Unit = {
    getDetails(info).get.dependencies.foreach(println)
  }

}

sealed abstract trait PackageDetailsRequest {
  def get: PackageDetails
  def foreach(func: PackageDetails => Unit): Unit
}

case class PackageDetailsCached(details: PackageDetails) extends PackageDetailsRequest {
  override def get: PackageDetails =
    details

  override def foreach(func: PackageDetails => Unit): Unit = {
    func(details)
  }
}

case class PackageDetailsFetched(details: Future[PackageDetails]) extends PackageDetailsRequest {
  override def get: PackageDetails =
    Await.result(details, Duration.Inf)

  override def foreach(func: PackageDetails => Unit): Unit = {
    details.foreach(func)(using ExecutionContext.global)
  }
}

class DummyLibraryManager extends LibraryManager(PackageManager.remotePackagesPath, ExtensionManager.userExtensionsPath, () => ())

class MetadataLoadingException(cause: Throwable) extends RuntimeException(cause)
