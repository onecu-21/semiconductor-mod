// Plays run-length coded black and white video from a ROM chip on a 4x3 panel
// (128x96 pixels) at 10 frames per second.
//
// Each ROM byte is {color, length}: that many pixels of one color, row by row.
// Runs stop at the end of a frame; a byte with length 0 ends the video.
// The frame rate counts on 200 kHz, which 28nm reaches without fail.
//
// screen = {we, y[7:0], x[7:0], r[7:0], g[7:0], b[7:0]}
module player(input clk, output reg [19:0] addr, input [7:0] data, output [40:0] screen);
    localparam FRAME = 15'd19999;   // cycles per frame, less one

    reg [14:0] timer = 0;
    reg drawing = 1;
    reg [6:0] left = 0;             // pixels left in the run
    reg color = 0;
    reg [6:0] x = 0, y = 0;
    initial addr = 0;

    wire we = drawing && left != 0;

    always @(posedge clk) begin
        timer <= timer == FRAME ? 15'd0 : timer + 15'd1;
        if (timer == FRAME) begin
            drawing <= 1;
            left <= 0;
            x <= 0;
            y <= 0;
        end else if (drawing) begin
            if (left == 0) begin
                if (data[6:0] == 0)
                    addr <= 0;          // start over
                else begin
                    color <= data[7];
                    left <= data[6:0];
                    addr <= addr + 20'd1;
                end
            end else begin
                left <= left - 7'd1;
                x <= x + 7'd1;          // 128 pixels wide
                if (x == 7'd127) begin
                    y <= y + 7'd1;
                    if (y == 7'd95) drawing <= 0;
                end
            end
        end
    end

    assign screen = {we, 1'b0, y, 1'b0, x, {24{color}}};
endmodule
