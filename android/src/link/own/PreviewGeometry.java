package link.own;

final class PreviewGeometry {
    private PreviewGeometry() {}

    static int orientation(int sensor, int display) {
        return (sensor - display + 360) % 360;
    }

    static float[] centerCrop(int viewWidth, int viewHeight, int frameWidth, int frameHeight, int orientation) {
        boolean rotated = orientation == 90 || orientation == 270;
        int width = rotated ? frameHeight : frameWidth;
        int height = rotated ? frameWidth : frameHeight;
        float scale = Math.max((float) viewWidth / width, (float) viewHeight / height);
        return new float[]{width * scale / viewWidth, height * scale / viewHeight};
    }
}
