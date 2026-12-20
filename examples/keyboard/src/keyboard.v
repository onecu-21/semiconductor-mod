// Draw on a display with the arrow keys. Space changes the pen color, C clears.
// Connect a keyboard to one face of the workbench and the display to another.
//
// keys has one bit per key: 0..25 A..Z, 36 space, 39 up, 40 down, 41 left, 42 right.
// screen = {we, y[4:0], x[4:0], r[7:0], g[7:0], b[7:0]}
module keyboard(input clk, input [63:0] keys, output [34:0] screen);
    reg [13:0] slow = 0;            // the pen moves about 12 times a second
    reg [4:0] px = 16, py = 16;
    reg [2:0] color = 1;
    reg was_space = 0;
    reg [9:0] wipe = 0;
    reg wiping = 1;                 // clear the screen at the start

    always @(posedge clk) begin
        slow <= slow + 14'd1;
        was_space <= keys[36];
        if (keys[36] && !was_space) color <= color == 3'd7 ? 3'd1 : color + 3'd1;
        if (keys[2]) wiping <= 1;
        if (wiping) begin
            wipe <= wipe + 10'd1;
            if (&wipe) wiping <= 0;
        end
        if (&slow) begin
            if (keys[39] && py != 0) py <= py - 5'd1;
            if (keys[40] && py != 31) py <= py + 5'd1;
            if (keys[41] && px != 0) px <= px - 5'd1;
            if (keys[42] && px != 31) px <= px + 5'd1;
        end
    end

    wire [23:0] ink = {{8{color[0]}}, {8{color[1]}}, {8{color[2]}}};
    assign screen = wiping ? {1'b1, wipe, 24'h000000} : {1'b1, py, px, ink};
endmodule
