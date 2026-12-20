// Plays video in eight shades on an 8x6 panel (256x192 pixels) at 10 frames
// per second. Make the ROM with `encode.py --hd`.
//
// Only changes are stored, so most pixels of a frame cost nothing. The ROM is
// a stream of operations:
//   {shade[2:0], length[4:0]}  draw that many pixels (length 1..31)
//   0x40, low, high            leave the next pixels as they are
//   0x20                       the frame is complete
//   0x00                       start the video again
//
// A scene cut takes longer than one frame to draw. Frames that fall due in the
// meantime are counted and drawn right after, so the video never drifts.
//
// screen = {we, y[7:0], x[7:0], r[7:0], g[7:0], b[7:0]}
module player_hd(input clk, output reg [21:0] addr, input [7:0] data, output [40:0] screen);
    localparam FRAME = 15'd29999;   // cycles per frame at 300 kHz, less one

    reg [14:0] timer = 0;
    reg [5:0] due = 1;              // frames that should be on the screen by now
    reg [15:0] at = 0;              // next pixel: {y, x}
    reg [4:0] left = 0;             // pixels left in the run
    reg [2:0] shade = 0;
    reg [1:0] skip = 0;             // bytes of a skip length still to read
    reg [7:0] low = 0;
    initial addr = 0;

    wire tick = timer == FRAME;
    wire we = left != 0;
    wire fetch = !we && due != 0;
    wire ends = fetch && skip == 0 && data == 8'h20;

    always @(posedge clk) begin
        timer <= tick ? 15'd0 : timer + 15'd1;
        due <= due + {5'd0, tick} - {5'd0, ends};
        if (we) begin
            left <= left - 5'd1;
            at <= at + 16'd1;
        end else if (fetch) begin
            addr <= addr + 22'd1;
            if (skip == 2) begin
                low <= data;
                skip <= 1;
            end else if (skip == 1) begin
                at <= at + {data, low};
                skip <= 0;
            end else if (data[4:0] != 0) begin
                shade <= data[7:5];
                left <= data[4:0];
            end else if (data == 8'h40)
                skip <= 2;
            else if (data == 8'h20)
                at <= 0;
            else begin
                addr <= 0;          // the end: start over
                at <= 0;
            end
        end
    end

    wire [7:0] grey = {shade, shade, shade[2:1]};
    assign screen = {we, at, grey, grey, grey};
endmodule
