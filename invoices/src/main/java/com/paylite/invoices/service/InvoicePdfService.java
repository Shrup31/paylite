package com.paylite.invoices.service;

import com.paylite.invoices.dto.InvoiceResponse;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Service
public class InvoicePdfService {

    private static final float LEFT_MARGIN = 50;
    private static final float START_Y = 750;
    private static final float LINE_GAP = 22;
    private static final float BOTTOM_MARGIN = 60;

    private final PDType1Font regularFont =
            new PDType1Font(Standard14Fonts.FontName.HELVETICA);

    private final PDType1Font boldFont =
            new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);

    public byte[] generate(InvoiceResponse invoice) {
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {

            List<PdfLine> lines = buildLines(invoice);

            PDPageContentStream content = null;
            float y = START_Y;

            try {
                for (PdfLine line : lines) {
                    if (content == null || y < BOTTOM_MARGIN) {
                        if (content != null) {
                            content.close();
                        }

                        PDPage page = new PDPage(PDRectangle.A4);
                        document.addPage(page);
                        content = new PDPageContentStream(document, page);

                        y = START_Y;
                    }

                    writeLine(content, line.text(), y, line.font(), line.size());
                    y -= LINE_GAP;
                }
            } finally {
                if (content != null) {
                    content.close();
                }
            }

            document.save(output);
            return output.toByteArray();

        } catch (IOException exception) {
            throw new IllegalStateException(
                    "Unable to generate invoice PDF", exception);
        }
    }

    private List<PdfLine> buildLines(InvoiceResponse invoice) {
        List<PdfLine> lines = new ArrayList<>();

        add(lines, "PAYLITE - INVOICE", boldFont, 20);
        add(lines, "Invoice Number: " + invoice.invoiceNumber(), regularFont, 10);
        add(lines, "Invoice ID: " + invoice.id(), regularFont, 10);
        add(lines, "Invoice Date: " + invoice.createdAt(), regularFont, 10);
        add(lines, "Due Date: " + invoice.dueDate(), regularFont, 10);
        add(lines, "Status: " + invoice.status(), boldFont, 11);

        add(lines, "", regularFont, 10);
        add(lines, "BILL TO", boldFont, 13);
        add(lines, "Customer: " + invoice.customerName(), regularFont, 11);
        add(lines, "Email: " + invoice.customerEmail(), regularFont, 11);

        add(lines, "", regularFont, 10);
        add(lines, "ITEM DETAILS", boldFont, 13);

        for (InvoiceResponse.InvoiceItemResponse item : invoice.items()) {
            add(lines,
                    item.itemName()
                            + " | Qty: " + item.quantity()
                            + " | Unit: " + money(item.unitPrice())
                            + " | Total: " + money(item.lineTotal()),
                    regularFont, 9);
        }

        add(lines, "", regularFont, 10);
        add(lines, "Subtotal: " + money(invoice.subtotal())
                + " " + invoice.currency(), regularFont, 11);

        add(lines, "Tax Rate: "
                + invoice.taxRate().multiply(BigDecimal.valueOf(100))
                + "%", regularFont, 11);

        add(lines, "Tax Amount: " + money(invoice.taxAmount())
                + " " + invoice.currency(), regularFont, 11);

        add(lines, "TOTAL: " + money(invoice.total())
                + " " + invoice.currency(), boldFont, 15);

        add(lines, "", regularFont, 10);
        add(lines, "Thank you for choosing PayLite!", regularFont, 11);

        return lines;
    }

    private void add(List<PdfLine> lines, String text,
                     PDType1Font font, int size) {
        lines.add(new PdfLine(text, font, size));
    }

    private void writeLine(PDPageContentStream content,
                           String text,
                           float y,
                           PDType1Font font,
                           int fontSize) throws IOException {

        content.beginText();
        content.setFont(font, fontSize);
        content.newLineAtOffset(LEFT_MARGIN, y);
        content.showText(safeText(text));
        content.endText();
    }

    private String money(BigDecimal amount) {
        return amount == null ? "0.00" : amount.toPlainString();
    }

    private String safeText(String value) {
        if (value == null) {
            return "";
        }
        return value.replaceAll("[^\\x20-\\x7E]", "?");
    }

    private record PdfLine(String text, PDType1Font font, int size) {
    }
}