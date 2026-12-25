package za.payroll.app;

import static za.payroll.engine.Money.show;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import org.openpdf.text.*;
import org.openpdf.text.pdf.*;
import za.payroll.app.Payroll.*;
import za.payroll.engine.Payslip.Line;

final class PayslipPdf {
  private static final Color INK = new Color(0x1c, 0x24, 0x38), QUIET = new Color(0x5b, 0x65, 0x7c), RULE = new Color(0xd5, 0xda, 0xe6);
  private static final Font TITLE = new Font(Font.HELVETICA, 20, Font.BOLD, INK), HEAD = new Font(Font.HELVETICA, 11, Font.BOLD, INK), BODY = new Font(Font.HELVETICA, 10, Font.NORMAL, INK), SMALL = new Font(Font.HELVETICA, 8, Font.NORMAL, QUIET);

  private PayslipPdf() {}

  static byte[] draw(String company, Run run, Slip slip) {
    var out = new ByteArrayOutputStream();
    var page = new Document(PageSize.A4, 54, 54, 54, 54);
    PdfWriter.getInstance(page, out);
    page.addTitle("Payslip, " + Payroll.MONTH.format(run.month()));
    page.open();
    page.add(new Paragraph(company, SMALL));
    page.add(new Paragraph("Payslip for " + Payroll.MONTH.format(run.month()), TITLE));
    var who = new Paragraph(slip.name() + ", " + slip.job(), BODY);
    who.setSpacingAfter(14);
    page.add(who);
    if (run.status().equals("DRAFT") || run.status().equals("SUBMITTED")) page.add(new Paragraph("DRAFT: not approved yet", new Font(Font.HELVETICA, 11, Font.BOLD, new Color(0xb4, 0x23, 0x18))));
    page.add(table("Earnings", slip.pay().earnings()));
    page.add(table("Deductions", slip.pay().deductions()));
    var net = new Paragraph("Take-home pay  " + show(slip.pay().net()), TITLE);
    net.setSpacingBefore(18);
    page.add(net);
    page.add(new Paragraph(slip.bankLast4() == null ? "No bank account on record" : "Paid to the account ending " + slip.bankLast4(), SMALL));
    var cost = new Paragraph("Your employer also pays %s UIF and %s skills levy for you. Sample data from a demonstration, not a real payslip.".formatted(show(slip.pay().employerUif()), show(slip.pay().employerSdl())), SMALL);
    cost.setSpacingBefore(18);
    page.add(cost);
    page.close();
    return out.toByteArray();
  }

  private static PdfPTable table(String heading, java.util.List<Line> lines) {
    var t = new PdfPTable(new float[] {3, 1});
    t.setWidthPercentage(100);
    t.setSpacingBefore(12);
    t.addCell(cell(new Phrase(heading, HEAD), Element.ALIGN_LEFT));
    t.addCell(cell(new Phrase(show(lines.stream().mapToLong(Line::cents).sum()), HEAD), Element.ALIGN_RIGHT));
    for (Line l : lines) {
      var words = new Phrase(l.label() + "\n", BODY);
      words.add(new Chunk(l.why(), SMALL));
      t.addCell(cell(words, Element.ALIGN_LEFT));
      t.addCell(cell(new Phrase(show(l.cents()), BODY), Element.ALIGN_RIGHT));
    }
    return t;
  }

  private static PdfPCell cell(Phrase words, int align) {
    var c = new PdfPCell(words);
    c.setBorder(Rectangle.BOTTOM);
    c.setBorderColor(RULE);
    c.setPadding(6);
    c.setHorizontalAlignment(align);
    return c;
  }
}
