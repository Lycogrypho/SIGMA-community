package it.grypho.scala.sigma.persistence

import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory
import scala.xml.{Elem, XML}
import scala.xml.factory.XMLLoader

/** SAX-based XML loader hardened against XXE and entity-expansion DoS.
  *
  * Every DOCTYPE declaration is rejected outright
  * (`disallow-doctype-decl = true`), and external-entity resolution is
  * disabled as defence-in-depth, so neither SYSTEM/PUBLIC entity injection
  * nor the "billion-laughs" expansion attack is possible regardless of the
  * SAX implementation in use.
  *
  * Use [[SafeXml.loadString]] as a drop-in for `scala.xml.XML.loadString`
  * wherever the input originates from an untrusted source (project files,
  * migration input, etc.).
  */
private[persistence] object SafeXml:

  private def hardenedLoader: XMLLoader[Elem] =
    val factory = SAXParserFactory.newInstance()
    factory.setNamespaceAware(true)
    factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
    factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
    val parser = factory.newSAXParser()
    // SIGMA F_0147 — the element depth a project may reach, the same on every JDK: secure processing
    // capped it at 100 on JDK 25 and left it unlimited on 17, so a condition JSON reads back
    // could be written to XML and not read from it.
    parser.setProperty("jdk.xml.maxElementDepth", Integer.valueOf(Nesting.MaxDocumentDepth))
    XML.withSAXParser(parser)

  def loadString(xml: String): Elem = hardenedLoader.loadString(xml)
