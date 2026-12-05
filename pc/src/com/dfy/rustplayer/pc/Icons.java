package com.dfy.rustplayer.pc;

import javax.swing.Icon;
import java.awt.*;
import java.awt.geom.*;

/**
 * 矢量图标：全部用 Java2D 现画，不依赖任何字体。
 * 之前用 "♫ ☁ ≡ ▤ 🔊 ▶" 这些字符贴，字体缺字就整排变空白（用户反馈"图标全丢了"）。
 */
final class Icons {

    private Icons() {
    }

    static Icon of(String kind, Color c, int size) {
        return new Vec(kind, c, size);
    }

    private static final class Vec implements Icon {
        private final String k;
        private final Color c;
        private final int s;

        Vec(String k, Color c, int s) {
            this.k = k;
            this.c = c;
            this.s = s;
        }

        public int getIconWidth() { return s; }

        public int getIconHeight() { return s; }

        public void paintIcon(Component comp, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g2.translate(x, y);
            double u = s / 16.0;
            g2.scale(u, u);
            g2.setColor(c);
            draw(g2, normalize(k));
            g2.dispose();
        }
    }

    /** 老的字符写法继续能用，统一映射到内部名字 */
    private static String normalize(String k) {
        if (k == null) return "";
        switch (k) {
            case "\u266B":   // ♫
            case "\u266A":   // ♪
                return "note";
            case "\u2601":   // ☁
                return "cloud";
            case "\u2261":   // ≡
                return "list";
            case "\u25A4":   // ▤
                return "queue";
            case "\u21BB":   // ↻
                return "convert";
            case "\u25B6":   // ▶
                return "play";
            case "\u275A\u275A":
            case "\u2759\u2759":
                return "pause";
            case "\u25C0\u25C0":
                return "prev";
            case "\u25B6\u25B6":
                return "next";
            case "\uD83D\uDD0A": // 🔊
                return "volume";
            case "\u23F0":   // ⏰
                return "alarm";
            default:
                return k;
        }
    }

    private static void draw(Graphics2D g, String kind) {
        g.setStroke(new BasicStroke(1.55f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        switch (kind) {
            case "note": {          // 曲库：双音符
                g.fill(new Ellipse2D.Double(2.0, 10.2, 4.4, 3.6));
                g.fill(new Ellipse2D.Double(9.4, 8.4, 4.4, 3.6));
                g.fill(new Rectangle2D.Double(5.3, 3.2, 1.5, 8.4));
                g.fill(new Rectangle2D.Double(12.7, 1.6, 1.5, 8.4));
                g.fill(new Polygon(new int[]{5, 7, 14, 14}, new int[]{3, 2, 1, 3}, 4));
                break;
            }
            case "cloud": {         // 在线
                Area a = new Area(new Ellipse2D.Double(2.2, 6.4, 6.6, 6.0));
                a.add(new Area(new Ellipse2D.Double(5.6, 3.8, 6.4, 7.0)));
                a.add(new Area(new RoundRectangle2D.Double(3.6, 8.0, 10.2, 4.6, 4.6, 4.6)));
                g.fill(a);
                break;
            }
            case "list": {          // 歌单：圆点 + 横线
                g.fill(new Ellipse2D.Double(1.4, 3.3, 2.4, 2.4));
                g.fill(new Ellipse2D.Double(1.4, 6.8, 2.4, 2.4));
                g.fill(new Ellipse2D.Double(1.4, 10.3, 2.4, 2.4));
                g.draw(new Line2D.Double(6.0, 4.5, 14.4, 4.5));
                g.draw(new Line2D.Double(6.0, 8.0, 14.4, 8.0));
                g.draw(new Line2D.Double(6.0, 11.5, 14.4, 11.5));
                break;
            }
            case "queue": {         // 队列：方块 + 横线
                g.fill(new RoundRectangle2D.Double(1.2, 2.6, 3.4, 3.4, 1.2, 1.2));
                g.fill(new RoundRectangle2D.Double(1.2, 6.3, 3.4, 3.4, 1.2, 1.2));
                g.fill(new RoundRectangle2D.Double(1.2, 10.0, 3.4, 3.4, 1.2, 1.2));
                g.draw(new Line2D.Double(6.6, 4.3, 14.6, 4.3));
                g.draw(new Line2D.Double(6.6, 8.0, 14.6, 8.0));
                g.draw(new Line2D.Double(6.6, 11.7, 11.0, 11.7));
                break;
            }
            case "convert": {       // 转换音轨：循环箭头
                g.draw(new Arc2D.Double(2.2, 2.2, 11.6, 11.6, 40, 250, Arc2D.OPEN));
                g.fill(new Polygon(new int[]{12, 15, 11}, new int[]{1, 4, 4}, 3));
                break;
            }
            case "play": {
                g.fill(new Polygon(new int[]{4, 13, 4}, new int[]{2, 8, 14}, 3));
                break;
            }
            case "pause": {
                g.fill(new RoundRectangle2D.Double(3.8, 2.6, 3.0, 10.8, 1.6, 1.6));
                g.fill(new RoundRectangle2D.Double(9.2, 2.6, 3.0, 10.8, 1.6, 1.6));
                break;
            }
            case "prev": {
                g.fill(new Polygon(new int[]{7, 7, 1}, new int[]{2, 14, 8}, 3));
                g.fill(new Polygon(new int[]{15, 15, 8}, new int[]{2, 14, 8}, 3));
                break;
            }
            case "next": {
                g.fill(new Polygon(new int[]{1, 1, 8}, new int[]{2, 14, 8}, 3));
                g.fill(new Polygon(new int[]{9, 9, 15}, new int[]{2, 14, 8}, 3));
                break;
            }
            case "volume": {        // 音量
                g.fill(new Polygon(new int[]{1, 5, 9, 9, 5, 1},
                        new int[]{5, 5, 1, 15, 11, 11}, 6));
                g.draw(new Arc2D.Double(7.6, 4.4, 6.4, 7.2, -60, 120, Arc2D.OPEN));
                g.draw(new Arc2D.Double(9.4, 2.4, 5.4, 11.2, -60, 120, Arc2D.OPEN));
                break;
            }
            case "alarm": {         // 定时
                g.draw(new Ellipse2D.Double(2.4, 3.6, 11.2, 11.2));
                g.draw(new Line2D.Double(8.0, 6.8, 8.0, 9.4));
                g.draw(new Line2D.Double(8.0, 9.4, 10.2, 10.6));
                g.draw(new Line2D.Double(2.6, 2.0, 5.2, 4.2));
                g.draw(new Line2D.Double(13.4, 2.0, 10.8, 4.2));
                break;
            }
            case "disc": {
                g.draw(new Ellipse2D.Double(1.2, 1.2, 13.6, 13.6));
                g.draw(new Ellipse2D.Double(4.4, 4.4, 7.2, 7.2));
                g.fill(new Ellipse2D.Double(6.9, 6.9, 2.2, 2.2));
                break;
            }
            case "plus": {
                g.draw(new Line2D.Double(8, 3, 8, 13));
                g.draw(new Line2D.Double(3, 8, 13, 8));
                break;
            }
            case "check": {
                g.draw(new Line2D.Double(3, 8.4, 6.6, 12));
                g.draw(new Line2D.Double(6.6, 12, 13, 4));
                break;
            }
            case "shuffle": {       // 随机：两路交叉箭头
                g.draw(new Line2D.Double(2.0, 4.2, 13.6, 11.8));
                g.draw(new Line2D.Double(2.0, 11.8, 13.6, 4.2));
                g.fill(new Polygon(new int[]{11, 14, 14}, new int[]{2, 3, 6}, 3));
                g.fill(new Polygon(new int[]{11, 14, 14}, new int[]{14, 13, 10}, 3));
                break;
            }
            case "repeat": {        // 列表循环：环形箭头
                g.draw(new Arc2D.Double(1.8, 3.0, 12.4, 10.0, 200, 300, Arc2D.OPEN));
                g.fill(new Polygon(new int[]{10, 14, 12}, new int[]{1, 4, 5}, 3));
                break;
            }
            case "repeat1": {       // 单曲循环：环形箭头 + 1
                g.draw(new Arc2D.Double(1.8, 3.0, 12.4, 10.0, 200, 300, Arc2D.OPEN));
                g.fill(new Polygon(new int[]{10, 14, 12}, new int[]{1, 4, 5}, 3));
                g.draw(new Line2D.Double(8.0, 6.4, 8.0, 10.2));
                g.draw(new Line2D.Double(6.6, 7.4, 8.0, 6.4));
                break;
            }
            case "eq": {            // 音效：三根推子
                g.draw(new Line2D.Double(3.2, 2.2, 3.2, 13.8));
                g.draw(new Line2D.Double(8.0, 2.2, 8.0, 13.8));
                g.draw(new Line2D.Double(12.8, 2.2, 12.8, 13.8));
                g.fill(new RoundRectangle2D.Double(1.6, 3.6, 3.2, 2.6, 1.2, 1.2));
                g.fill(new RoundRectangle2D.Double(6.4, 8.4, 3.2, 2.6, 1.2, 1.2));
                g.fill(new RoundRectangle2D.Double(11.2, 5.2, 3.2, 2.6, 1.2, 1.2));
                break;
            }
            default:
                break;
        }
    }
}
