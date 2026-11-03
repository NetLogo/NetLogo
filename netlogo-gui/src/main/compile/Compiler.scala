// (C) Uri Wilensky. https://github.com/NetLogo/NetLogo

package org.nlogo.compile

import java.util.Locale

import org.nlogo.api.{ ExtensionManager, LibraryManager, SourceOwner, World }
import org.nlogo.core.{ BundledModule, CompilationEnvironment, CompilerException, CompilerUtilitiesInterface, Dialect,
                        Femto, FileModule, FrontEndInterface, ProcedureSyntax, Program, Token, TokenType }
import org.nlogo.nvm.{ CompilerFlags, CompilerResults, ImportHandler, IncludeSource, PresentationCompilerInterface,
                       Procedure }
import org.nlogo.util.PathUtils

import scala.collection.immutable.ListMap
import scala.util.Try

// This is intended to be called from Java as well as Scala, so @throws declarations are included.
// No other classes in this package are public. - ST 2/20/08, 4/9/08, 1/21/09

class Compiler(dialect: Dialect) extends PresentationCompilerInterface {

  val defaultDialect = dialect

  val utilities =
    Femto.scalaSingleton[CompilerUtilitiesInterface]("org.nlogo.parse.CompilerUtilities")

  def frontEnd =
    Femto.scalaSingleton[FrontEndInterface]("org.nlogo.parse.FrontEnd")

  // tokenizer singletons
  val parserTokenizer = Femto.scalaSingleton[org.nlogo.core.TokenizerInterface]("org.nlogo.lex.Tokenizer")

  // some private helpers
  private type ProceduresMap = ListMap[(String, Option[String]), Procedure]
  private val noProcedures: ProceduresMap = ListMap.empty[(String, Option[String]), Procedure]

  // used to compile the Code tab, including declarations
  @throws(classOf[CompilerException])
  def compileProgram( source: String, program: Program, extensionManager: ExtensionManager
                    , libManager: LibraryManager, compilationEnv: CompilationEnvironment): CompilerResults = {
    val (procedures, newProgram) =
      CompilerMain.compile( Map("" -> source), None, program, false, noProcedures
                          , extensionManager, libManager, compilationEnv)

    new CompilerResults(procedures, newProgram)
  }

  // used to compile the Code tab with additional sources
  // (like system dynamics modeler)
  @throws(classOf[CompilerException])
  def compileProgram( source: String, additionalSources: Seq[SourceOwner], program: Program
                    , extensionManager: ExtensionManager, libManager: LibraryManager
                    , compilationEnv: CompilationEnvironment, shouldAutoInstallLibs: Boolean): CompilerResults = {
    val sources =
      Map("" -> source) ++ additionalSources.map(additionalSource =>
          additionalSource.classDisplayName -> additionalSource.innerSource).toMap

    val (procedures, newProgram) =
      CompilerMain.compile(sources, None, program, false, noProcedures, extensionManager, libManager, compilationEnv, shouldAutoInstallLibs)

    new CompilerResults(procedures, newProgram)
  }

  //NOTE: This doesn't actually pay attention to flags, at the moment
  def compileProgram(
    source:                 String,
    program:                Program,
    extensionManager:       ExtensionManager,
    libManager:             LibraryManager,
    compilationEnvironment: CompilationEnvironment,
    shouldAutoInstallLibs:  Boolean,
    flags:                  CompilerFlags): CompilerResults = {
      compileProgram(source, Seq(), program, extensionManager, libManager, compilationEnvironment, shouldAutoInstallLibs)
  }

  def makeLiteralReporter(value: AnyRef): org.nlogo.nvm.Reporter =
    Literals.makeLiteralReporter(value)

  // used to compile a single procedures only, from outside the Code tab
  @throws(classOf[CompilerException])
  def compileMoreCode(
    source:           String,
    displayName:      Option[String],
    program:          Program,
    oldProcedures:    ProceduresMap,
    extensionManager: ExtensionManager,
    libManager:       LibraryManager,
    compilationEnv:   CompilationEnvironment): CompilerResults = {

    // drop the wrapping TO from the front and the wrapping END and EOF from the end, leaving only
    // the contents of the target loose procedure, which should not contain any keywords (Isaac B 7/11/25)
    frontEnd.tokenizeForColorization(source, dialect, extensionManager).drop(1).dropRight(2)
      .find(_.tpe == TokenType.Keyword).foreach { token =>

      throw CompilerException(s"Keyword ${token.text.toUpperCase(Locale.ENGLISH)} cannot be used in this context.",
                              token.start, token.end, token.sourceLocation.filename)
    }

    val (procedures, newProgram) =
      CompilerMain.compile( Map("" -> source), displayName, program, true
                          , oldProcedures, extensionManager, libManager, compilationEnv)
    new CompilerResults(procedures, newProgram)
  }

  //NOTE: This doesn't actually pay attention to flags, at the moment
  def compileMoreCode(
    source:                 String,
    displayName:            Option[String],
    program:                Program,
    oldProcedures:          Procedure.ProceduresMap,
    extensionManager:       ExtensionManager,
    libManager:             LibraryManager,
    compilationEnvironment: CompilationEnvironment,
    flags:                  CompilerFlags): CompilerResults = {
      compileMoreCode(source, displayName, program, oldProcedures, extensionManager, libManager, compilationEnvironment)
  }

  // these two used by input boxes
  @throws(classOf[CompilerException])
  def checkCommandSyntax(source: String, program: Program, procedures: ProceduresMap, extensionManager: ExtensionManager, parse: Boolean, compilationEnv: CompilationEnvironment): Unit = {
    checkSyntax("to __bogus-name " + source + "\nend",
                true, program, procedures, extensionManager, parse, compilationEnv)
  }
  @throws(classOf[CompilerException])
  def checkReporterSyntax(source: String, program: Program, procedures: ProceduresMap, extensionManager: ExtensionManager, parse: Boolean, compilationEnv: CompilationEnvironment): Unit = {
    checkSyntax("to-report __bogus-name report " + source + "\nend",
                true, program, procedures, extensionManager, parse, compilationEnv)
  }

  // this function tries to go as far as possible, but throws an exception if there is
  // a syntax error. It assumes that any unrecognized tokens are unknown variables.
  // The FrontEnd is currently not quite forgiving enough, but we will use it for the moment.
  // Additionally, the compiler doesn't currently work for 3D prims, so that will also need to be fixed.
  // this also always parses, which probably isn't desirable, but we don't have an option at this point
  @throws(classOf[CompilerException])
  private def checkSyntax(source: String, subprogram: Boolean, program: Program, oldProcedures: ProceduresMap, extensionManager: ExtensionManager, parse: Boolean, compilationEnv: CompilationEnvironment): Unit = {

    val oldProceduresListMap = ListMap[(String, Option[String]), Procedure](oldProcedures.toSeq*)
    val (topLevelDefs, feStructureResults) =
      frontEnd.frontEnd(source, None, program, subprogram, oldProceduresListMap, extensionManager)
  }

  /// TODO: remove all direct dependencies on world by having below methods take an ImportHandler
  //  instead of World and ExtensionManager - RG 10/29/15

  @throws(classOf[CompilerException])
  def readFromString(source: String): AnyRef =
    utilities.readFromString(source)

  // will probably need a way to determine the 3D-ness of the current language, not worried about that at the moment
  @throws(classOf[CompilerException])
  def readFromString(source: String, world: World, extensionManager: ExtensionManager): AnyRef = {
    val literalImportHandler = new ImportHandler(world, extensionManager)
    utilities.readFromString(source, literalImportHandler)
  }

  @throws(classOf[CompilerException])
  def readNumberFromString(source: String, world: World, extensionManager: ExtensionManager): java.lang.Double = {
    val literalImportHandler = new ImportHandler(world, extensionManager)
    utilities.readNumberFromString(source, literalImportHandler)
  }

  @throws(classOf[CompilerException])
  @throws(classOf[java.io.IOException])
  def readFromFile(currFile: org.nlogo.core.File, world: World, extensionManager: ExtensionManager): AnyRef = {
    val literalImportHandler = new ImportHandler(world, extensionManager)
    utilities.readFromFile(currFile, literalImportHandler)
  }

  // used for procedures menu
  def findProcedurePositions(source: String): Map[String, ProcedureSyntax] =
    frontEnd.findProcedurePositions(source, Some(dialect))

  def findAllImportedFiles(
    source: String,
    compilationEnvironment: CompilationEnvironment,
    currentFile: Option[String] = None,
    oldPaths: Set[String] = Set()
  ): Seq[String] = {
    val imports = frontEnd.findImports(source).flatMap { (upCount, imp) =>
      compilationEnvironment.findBundledImport(imp)
        .orElse(compilationEnvironment.resolveModulePath(currentFile, upCount, imp, false).toOption)
    }

    val paths = imports.flatMap {
      case FileModule(_, path, paths, _) =>
        path +: paths

      case BundledModule(path, files) =>
        path +: files.map(_.path)
    }

    val sources = imports.flatMap {
      case FileModule(_, path, paths, _) =>
        (path +: paths).flatMap(x => Try(compilationEnvironment.getSource(x)).toOption)

      case BundledModule(path, files) =>
        files.map(_.source)
    }

    def findRecursively(source: String, path: String): Seq[String] = {
      if (oldPaths contains path) {
        Seq()
      } else {
        findAllImportedFiles(source, compilationEnvironment, Some(path), oldPaths + path)
      }
    }

    paths ++ (sources zip paths).flatMap(findRecursively)
  }

  // used for includes menu
  @throws(classOf[CompilerException])
  def findIncludes(name: String, source: String, env: CompilationEnvironment): Option[Map[String, IncludeSource]] = {
    val includes = frontEnd.findIncludes(source)
    val includesMap =
      if (includes.isEmpty) { // this allows the includes menu to be displayed for __includes []
        // This is a workaround for slow tokenizing/parsing when looking for `__includes`.  We do a quick/basic regex
        // check and do not do the big parsing if the declaration doesn't exist in the file.  A better way is probably
        // to update the `findIncludes()` API to return `Some(Seq())` when `__includes []` exists and `None` when it does
        // not, but I don't want to make that big a change at the moment.  -Jeremy B November 2020
        if (!FrontEndInterface.hasIncludes(source)) {
          None
        } else {
          parserTokenizer.tokenizeString(source)
            .find(t => t.text.equalsIgnoreCase("__includes"))
            .map(_ => Map.empty[String, IncludeSource])
        }
      } else
        Some((includes zip includes.map(i => IncludeSource(PathUtils.standardize(env.resolvePath(i)), false))).toMap)

    val imports = findAllImportedFiles(source, env)
    val importsMap = Some((imports zip imports.map { i =>
      IncludeSource(PathUtils.standardize(env.resolvePath(i)), true)
    }).toMap)

    Some(includesMap.getOrElse(Map.empty[String, IncludeSource]) ++
         importsMap.getOrElse(Map.empty[String, IncludeSource]))
  }

  // used by IdentifierEditor (Isaac B 7/15/25)
  def isValidIdentifier(s: String, extensionManager: ExtensionManager) = {
    val iterator = frontEnd.tokenizeForColorizationIterator(s, defaultDialect, extensionManager)
                           .takeWhile(_.tpe != TokenType.Eof)

    iterator.filter(_.tpe == TokenType.Ident).size == 1
  }

  // used by CommandLine
  def isReporter(s: String, program: Program, procedures: ProceduresMap, extensionManager: ExtensionManager, compilationEnv: CompilationEnvironment) = {
    val proceduresListMap = ListMap[(String, Option[String]), Procedure](procedures.toSeq*)
    utilities.isReporter(s, program, proceduresListMap, extensionManager)
  }

  // used by the indenter. we always use the 2D tokenizer since it doesn't matter in this context
  def getTokenAtPosition(source: String, position: Int): Token =
    parserTokenizer.getTokenAtPosition(source, position).orNull

  // this is for the syntax-highlighting editor
  def tokenizeForColorization(source: String, extensionManager: ExtensionManager): Array[Token] =
    frontEnd.tokenizeForColorization(source, defaultDialect, extensionManager).toArray
  def tokenizeForColorizationIterator(source: String, extensionManager: ExtensionManager): Iterator[Token] =
    frontEnd.tokenizeForColorizationIterator(source, defaultDialect, extensionManager)

  def tokenizeWithWhitespace(source: String, extensionManager: ExtensionManager): Iterator[Token] =
    frontEnd.tokenizeWithWhitespace(source, defaultDialect, extensionManager)

}
