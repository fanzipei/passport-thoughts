package io.github.passportlink.test;

public final class StudyPagesTest {
    public static void main(String[] args) {
        assert StudyPages.THOUGHT_LINE_SPACING == 1.2f;
        assert StudyPages.THOUGHT_LINE_SPACING > 1.0f;
        byte[] gray = StudyPages.binaryGray(new byte[] {(byte) 0x80, 0x40, 0x20, 0x10});
        assert java.util.Arrays.equals(gray, new byte[] {(byte) 0xc0, 0, 0x30, 0,
                0x0c, 0, 0x03, 0}) : java.util.Arrays.toString(gray);
        System.out.println("StudyPages ordinary-thought spacing and full-resolution binary gray: PASS");
    }
}
